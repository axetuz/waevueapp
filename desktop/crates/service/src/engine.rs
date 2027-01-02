//! A core as a child process, see android/backend/desktop.go and desktop/cores: a JSON request a line to its
//! input, a JSON answer a line from its output. It ends by itself when its input closes.

use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    cell::{Cell, RefCell},
    collections::HashMap,
    io,
    path::Path,
    process::Stdio,
    rc::Rc,
    time::Duration,
};
use tokio::{
    io::{AsyncBufReadExt, AsyncWriteExt, BufReader},
    process::{Child, ChildStdin, ChildStdout, Command},
    sync::{Mutex, Notify, oneshot},
    task::spawn_local,
    time::timeout,
};
use waevue_ipc::Core;

/// Only these programs are ever started, whatever the app asks for.
fn program(core: Core) -> &'static str {
    match core {
        Core::Xray if cfg!(windows) => "waevue-engine.exe",
        Core::Xray => "waevue-engine",
        Core::Mihomo if cfg!(windows) => "waevue-mihomo.exe",
        Core::Mihomo => "waevue-mihomo",
    }
}

#[derive(Deserialize)]
struct Answer {
    id: i64,
    #[serde(default)]
    error: String,
    #[serde(default)]
    value: Value,
}

type Waiting = Rc<RefCell<HashMap<i64, oneshot::Sender<Result<Value, String>>>>>;

pub struct Engine {
    pub core: Core,
    child: Mutex<Child>,
    input: Mutex<Option<ChildStdin>>,
    waiting: Waiting,
    sequence: Cell<i64>,
    ended: Rc<Ended>,
}

#[derive(Default)]
struct Ended {
    yes: Cell<bool>,
    notify: Notify,
}

impl Engine {
    /// The core and its files lie next to the service, in a folder that only administrators can change.
    pub fn spawn(folder: &Path, core: Core) -> io::Result<Self> {
        let mut command = Command::new(folder.join(program(core)));
        command.arg("-assets").arg(folder).current_dir(folder);
        command
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .kill_on_drop(true);
        #[cfg(windows)]
        command.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
        let mut child = command.spawn()?;
        let (input, output) = (child.stdin.take(), child.stdout.take());
        let engine = Self {
            core,
            child: Mutex::new(child),
            input: Mutex::new(input),
            waiting: Waiting::default(),
            sequence: Cell::new(0),
            ended: Rc::default(),
        };
        if let Some(output) = output {
            spawn_local(read_answers(
                output,
                engine.waiting.clone(),
                engine.ended.clone(),
            ));
        }
        Ok(engine)
    }

    pub async fn ask(
        &self,
        command: &str,
        mut request: Value,
        limit: Duration,
    ) -> Result<Value, String> {
        let id = self.sequence.get() + 1;
        self.sequence.set(id);
        request["id"] = json!(id);
        request["cmd"] = json!(command);
        let mut line = request.to_string().into_bytes();
        line.push(b'\n');
        let (sender, answer) = oneshot::channel();
        self.waiting.borrow_mut().insert(id, sender);
        let exchange = async {
            match self.input.lock().await.as_mut() {
                Some(input) if !self.ended.yes.get() => {
                    input.write_all(&line).await.map_err(|_| stopped())?
                }
                _ => return Err(stopped()),
            }
            answer.await.map_err(|_| stopped())?
        };
        let result = timeout(limit, exchange).await;
        self.waiting.borrow_mut().remove(&id);
        result.unwrap_or_else(|_| Err("Ядро не ответило вовремя".into()))
    }

    /// Returns when the core has ended, whatever the reason.
    pub async fn ended(&self) {
        while !self.ended.yes.get() {
            self.ended.notify.notified().await;
        }
    }

    pub fn is_running(&self) -> bool {
        !self.ended.yes.get()
    }

    /// Lets the core remove the interface, and ends it by force only when it does not.
    pub async fn shutdown(&self) {
        self.input.lock().await.take();
        let mut child = self.child.lock().await;
        if timeout(Duration::from_secs(8), child.wait()).await.is_err() {
            let _ = child.kill().await;
        }
    }
}

fn stopped() -> String {
    "Ядро остановилось".into()
}

async fn read_answers(output: ChildStdout, waiting: Waiting, ended: Rc<Ended>) {
    let mut lines = BufReader::new(output).lines();
    while let Ok(Some(line)) = lines.next_line().await {
        let Ok(answer) = serde_json::from_str::<Answer>(&line) else {
            continue;
        };
        if let Some(sender) = waiting.borrow_mut().remove(&answer.id) {
            let _ = sender.send(if answer.error.is_empty() {
                Ok(answer.value)
            } else {
                Err(answer.error)
            });
        }
    }
    // Everyone who still waits gets an error: their senders are dropped.
    waiting.borrow_mut().clear();
    ended.yes.set(true);
    ended.notify.notify_waiters();
}
