//! Answers the requests of the app and keeps the state of the tunnel.

use crate::{Outcome, dns, engine::Engine};
use serde_json::{Value, json};
use std::{
    cell::{Cell, RefCell},
    path::PathBuf,
    rc::Rc,
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::{
    sync::{Mutex, Semaphore},
    task::{LocalSet, spawn_local},
    time::{sleep, timeout},
};
use waevue_ipc::{
    Connection, Core, Listener, Phase, Request, Server, Status, Tunnel, VERSION, is_admin, peer,
};

/// How long the core stays without a tunnel after the last request.
const IDLE: Duration = Duration::from_secs(60);
/// A core that stops is started again, but not more often than this many times a minute.
const RESTARTS: usize = 3;
/// The pauses between the tries to start one again: after sleep the network needs some time.
const PAUSES: [Duration; 3] = [
    Duration::from_secs(2),
    Duration::from_secs(5),
    Duration::from_secs(10),
];

const FOREIGN: &str = "VPN включил другой пользователь этого компьютера";

pub async fn serve(stop: impl Future<Output = ()>) -> Outcome {
    let folder = std::env::current_exe()?
        .parent()
        .ok_or("нет папки службы")?
        .to_owned();
    dns::restore_after_crash();
    let mut listener = Listener::new()?;
    let service = Rc::new(Service::new(folder));
    let tasks = LocalSet::new();
    tasks.spawn_local(service.clone().rest());
    tasks
        .run_until(async {
            tokio::pin!(stop);
            // Few enough not to be flooded by a program of a user.
            let places = Arc::new(Semaphore::new(16));
            loop {
                let place = places.clone().acquire_owned().await;
                let connection = tokio::select! {
                    connection = listener.accept() => connection,
                    () = &mut stop => break,
                };
                match connection {
                    Ok(connection) => {
                        let service = service.clone();
                        spawn_local(async move {
                            let _place = place;
                            let _ = service.answer(connection).await;
                        });
                    }
                    Err(_) => sleep(Duration::from_millis(100)).await,
                }
            }
            service.stop().await;
        })
        .await;
    Ok(())
}

struct Session {
    tunnel: Tunnel,
    user: String,
    since: Instant,
    engine: Rc<Engine>,
}

struct Service {
    folder: PathBuf,
    phase: Cell<Phase>,
    error: RefCell<Option<String>>,
    session: RefCell<Option<Session>>,
    /// Cores without a tunnel, for checks and pings, at most one of a kind, and the user they work for.
    spares: RefCell<Vec<(Rc<Engine>, String)>>,
    used: Cell<Instant>,
    log: Cell<(u8, bool)>,
    restarts: RefCell<Vec<Instant>>,
    /// Connecting, switching and disconnecting go one after another.
    change: Mutex<()>,
    probes: Semaphore,
}

impl Service {
    fn new(folder: PathBuf) -> Self {
        Self {
            folder,
            phase: Cell::default(),
            error: RefCell::default(),
            session: RefCell::default(),
            spares: RefCell::default(),
            used: Cell::new(Instant::now()),
            log: Cell::new((2, false)),
            restarts: RefCell::default(),
            change: Mutex::new(()),
            probes: Semaphore::new(4),
        }
    }

    async fn answer(self: Rc<Self>, mut connection: Connection) -> std::io::Result<()> {
        let request = timeout(
            Duration::from_secs(5),
            waevue_ipc::read_frame::<Request>(&mut connection),
        )
        .await??;
        let answer = match peer(&connection) {
            Some(user) => self.handle(request, user).await,
            None => Err("Служба не узнала пользователя".into()),
        };
        timeout(
            Duration::from_secs(5),
            waevue_ipc::write_frame(&mut connection, &answer),
        )
        .await??;
        // On Windows closing the pipe drops what the app has not read yet: it closes its end first.
        let _ = timeout(
            Duration::from_secs(2),
            tokio::io::AsyncReadExt::read_u8(&mut connection),
        )
        .await;
        Ok(())
    }

    async fn handle(self: &Rc<Self>, request: Request, user: String) -> Result<Value, String> {
        if matches!(request, Request::Status) {
            return Ok(json!(self.status(&user).await));
        }
        self.used.set(Instant::now());
        if self.is_foreign(&user) {
            return Err(FOREIGN.into());
        }
        let second = Duration::from_secs(1);
        match request {
            Request::Status => unreachable!("answered above"),
            Request::Connect(tunnel) => self.connect(*tunnel, user).await.map(|()| Value::Null),
            Request::Switch { server, profile } => self
                .switch(server, profile, &user)
                .await
                .map(|()| Value::Null),
            Request::Disconnect => {
                self.stop().await;
                Ok(Value::Null)
            }
            Request::Check { core, profiles } => {
                let engine = self.engine(&user, core)?;
                let mut accepted = Vec::with_capacity(profiles.len());
                for profile in profiles.iter().take(2048) {
                    let good = engine
                        .ask("check", json!({ "profile": profile }), 5 * second)
                        .await?;
                    accepted.push(good == json!(true));
                }
                let _ = engine.ask("trim", json!({}), second).await;
                Ok(json!(accepted))
            }
            Request::Probe {
                core,
                profile,
                direct,
            } => {
                let engine = self.engine(&user, core)?;
                let _place = self.probes.acquire().await;
                engine
                    .ask(
                        if direct { "ping" } else { "probe" },
                        json!({ "profile": profile }),
                        8 * second,
                    )
                    .await
            }
            Request::Inspect { core, profile } => {
                let engine = self.engine(&user, core)?;
                let _place = self.probes.acquire().await;
                engine
                    .ask("inspect", json!({ "profile": profile }), 15 * second)
                    .await
            }
            Request::Info => self.running()?.ask("info", json!({}), 10 * second).await,
            Request::Rules { rules } => {
                self.engine(&user, Core::Xray)?
                    .ask("rules", json!({ "rules": rules }), 15 * second)
                    .await
            }
            Request::Geo => {
                self.engine(&user, Core::Xray)?
                    .ask("geo", json!({}), 15 * second)
                    .await
            }
            Request::Traffic { after } => {
                self.running()?
                    .ask("traffic", json!({ "after": after }), 3 * second)
                    .await
            }
            Request::Apps => self.running()?.ask("apps", json!({}), 3 * second).await,
            Request::Connections { app } => {
                self.running()?
                    .ask("connections", json!({ "app": app }), 3 * second)
                    .await
            }
            Request::AppRules { rules } => {
                let engine = self.running()?;
                engine
                    .ask("app_rules", json!({ "apps": rules }), 3 * second)
                    .await?;
                if let Some(session) = self.session.borrow_mut().as_mut() {
                    session.tunnel.apps = rules;
                }
                Ok(Value::Null)
            }
            Request::Close { app, connection } => {
                self.running()?
                    .ask(
                        "close",
                        json!({ "app": app, "conn": connection }),
                        3 * second,
                    )
                    .await
            }
            Request::Logs { after } => {
                self.any_engine(&user)?
                    .ask("logs", json!({ "after": after }), 3 * second)
                    .await
            }
            Request::LogLevel { level, access } => {
                self.log.set((level.min(4), access));
                self.set_log_level(&*self.any_engine(&user)?).await;
                Ok(Value::Null)
            }
        }
    }

    fn is_foreign(&self, user: &str) -> bool {
        !is_admin(user)
            && self
                .session
                .borrow()
                .as_ref()
                .is_some_and(|session| session.user != user)
    }

    async fn status(&self, user: &str) -> Status {
        let mut status = Status {
            version: VERSION.into(),
            phase: self.phase.get(),
            ..Status::default()
        };
        if self.is_foreign(user) {
            status.foreign = true;
            return status;
        }
        status.error = self.error.borrow().clone();
        let engine = self.session.borrow().as_ref().map(|session| {
            status.server = Some(session.tunnel.server.clone());
            status.core = session.tunnel.core;
            status.uptime = session.since.elapsed().as_secs();
            session.engine.clone()
        });
        if let Some(engine) = engine
            && status.phase == Phase::On
            && let Ok(traffic) = engine
                .ask("totals", json!({}), Duration::from_secs(1))
                .await
        {
            status.down = traffic[0].as_u64().unwrap_or(0);
            status.up = traffic[1].as_u64().unwrap_or(0);
        }
        status
    }

    /// The core of the running tunnel.
    fn running(&self) -> Result<Rc<Engine>, String> {
        let session = self.session.borrow();
        let engine = session.as_ref().map(|session| session.engine.clone());
        engine.ok_or_else(|| "VPN не включён".into())
    }

    /// The one that has something to say: of the tunnel, of the last check, or a new one.
    fn any_engine(&self, user: &str) -> Result<Rc<Engine>, String> {
        let last = self.spares.borrow().last().map(|(engine, _)| engine.core);
        self.running()
            .or_else(|_| self.engine(user, last.unwrap_or_default()))
    }

    /// The core of the tunnel, or one of the wanted kind that is only there to check and measure.
    fn engine(&self, user: &str, core: Core) -> Result<Rc<Engine>, String> {
        if let Ok(engine) = self.running()
            && engine.core == core
        {
            return Ok(engine);
        }
        let mut spares = self.spares.borrow_mut();
        // Its log names the servers of a user, so another one gets a new core.
        spares.retain(|(engine, owner)| engine.is_running() && owner == user);
        if let Some((engine, _)) = spares.iter().find(|(engine, _)| engine.core == core) {
            return Ok(engine.clone());
        }
        let engine = self.spawn(core)?;
        spares.push((engine.clone(), user.into()));
        Ok(engine)
    }

    /// Ends the cores without a tunnel.
    async fn end_spares(&self) {
        let spares = self.spares.take();
        for (engine, _) in spares {
            engine.shutdown().await;
        }
    }

    fn spawn(&self, core: Core) -> Result<Rc<Engine>, String> {
        let engine = Engine::spawn(&self.folder, core);
        let engine = Rc::new(engine.map_err(|e| format!("Ядро не запускается: {e}"))?);
        if self.log.get() != (2, false) {
            let (engine, (level, access)) = (engine.clone(), self.log.get());
            spawn_local(async move {
                let level = json!({ "level": level, "access": access });
                let _ = engine.ask("level", level, Duration::from_secs(2)).await;
            });
        }
        Ok(engine)
    }

    async fn set_log_level(&self, engine: &Engine) {
        let (level, access) = self.log.get();
        let _ = engine
            .ask(
                "level",
                json!({ "level": level, "access": access }),
                Duration::from_secs(2),
            )
            .await;
    }

    async fn connect(self: &Rc<Self>, tunnel: Tunnel, user: String) -> Result<(), String> {
        let _change = self.change.lock().await;
        if self.session.borrow().is_some() {
            return Err("VPN уже включён".into());
        }
        self.restarts.borrow_mut().clear();
        self.start(tunnel, user, Phase::Off).await
    }

    /// Starts a core with a tunnel. `otherwise` is the phase to go to when it does not work out.
    async fn start(
        self: &Rc<Self>,
        tunnel: Tunnel,
        user: String,
        otherwise: Phase,
    ) -> Result<(), String> {
        self.phase.set(Phase::Starting);
        self.error.replace(None);
        let started = self.raise(&tunnel).await;
        match started {
            Ok(engine) => {
                let session = Session {
                    tunnel,
                    user,
                    since: Instant::now(),
                    engine: engine.clone(),
                };
                self.session.replace(Some(session));
                self.phase.set(Phase::On);
                spawn_local(self.clone().watch(engine));
                Ok(())
            }
            Err(e) => {
                self.phase.set(otherwise);
                self.error.replace(Some(e.clone()));
                Err(e)
            }
        }
    }

    async fn raise(&self, tunnel: &Tunnel) -> Result<Rc<Engine>, String> {
        // They may hold this user's log, but next to the one of the tunnel they would only take memory.
        self.end_spares().await;
        let engine = self.spawn(tunnel.core)?;
        let request = json!({
            "profile": tunnel.profile,
            "routes": tunnel.routes,
            "apps": tunnel.apps,
            "tunnel": {
                "mtu": tunnel.mtu, "dns": tunnel.dns, "ads": tunnel.ads, "strict": tunnel.strict, "ipv6": has_ipv6(),
                "auto6": tunnel.auto_ipv6,
            },
        });
        let mut started = engine
            .ask("start", request, Duration::from_secs(45))
            .await
            .map(|_| ());
        if started.is_ok() {
            // Names must not be asked for outside the tunnel: rather no tunnel than one that leaks them.
            started = dns::apply(&tunnel.dns)
                .await
                .map_err(|e| format!("Не удалось настроить DNS: {e}"));
        }
        if let Err(e) = started {
            dns::revert().await;
            engine.shutdown().await;
            return Err(e);
        }
        Ok(engine)
    }

    async fn switch(&self, server: Server, profile: Value, user: &str) -> Result<(), String> {
        let _change = self.change.lock().await;
        if self.is_foreign(user) {
            return Err(FOREIGN.into());
        }
        let engine = self
            .session
            .borrow()
            .as_ref()
            .map(|session| session.engine.clone())
            .ok_or("VPN не включён")?;
        engine
            .ask(
                "switch",
                json!({ "profile": profile }),
                Duration::from_secs(10),
            )
            .await?;
        if let Some(session) = self.session.borrow_mut().as_mut() {
            session.tunnel.server = server;
            session.tunnel.profile = profile;
            session.since = Instant::now();
        }
        Ok(())
    }

    async fn stop(&self) {
        let _change = self.change.lock().await;
        let session = self.session.borrow_mut().take();
        if let Some(session) = session {
            self.phase.set(Phase::Stopping);
            dns::revert().await;
            session.engine.shutdown().await;
        }
        self.end_spares().await;
        self.error.replace(None);
        self.phase.set(Phase::Off);
    }

    /// Starts the tunnel again when its core stops without being asked to.
    async fn watch(self: Rc<Self>, engine: Rc<Engine>) {
        engine.ended().await;
        let mut change = self.change.lock().await;
        let lost = {
            let mut session = self.session.borrow_mut();
            match session.as_ref() {
                Some(current) if Rc::ptr_eq(&current.engine, &engine) => session.take(),
                _ => None,
            }
        };
        let Some(Session { tunnel, user, .. }) = lost else {
            return;
        };
        let minute = Duration::from_secs(60);
        let often = {
            let mut restarts = self.restarts.borrow_mut();
            restarts.retain(|time| time.elapsed() < minute);
            restarts.push(Instant::now());
            restarts.len() > RESTARTS
        };
        if !often {
            for pause in PAUSES.map(Some).into_iter().chain([None]) {
                let again = self.start(tunnel.clone(), user.clone(), Phase::Starting);
                if again.await.is_ok() {
                    return;
                }
                self.error.replace(None);
                let Some(pause) = pause else { break };
                // The user may disconnect meanwhile.
                drop(change);
                sleep(pause).await;
                change = self.change.lock().await;
                if self.phase.get() != Phase::Starting || self.session.borrow().is_some() {
                    return;
                }
            }
        }
        dns::revert().await;
        self.phase.set(Phase::Failed);
        let text = "Ядро остановилось. Трафик идёт без VPN, подключитесь снова.";
        self.error.replace(Some(text.into()));
    }

    /// Ends the spare cores when nobody has asked for anything for a while.
    async fn rest(self: Rc<Self>) {
        loop {
            sleep(IDLE / 2).await;
            if self.used.get().elapsed() > IDLE {
                self.end_spares().await;
            }
        }
    }
}

/// Whether the system lets an interface have an IPv6 address. Windows does; Xray handles the exceptions.
fn has_ipv6() -> bool {
    if cfg!(target_os = "linux") {
        std::fs::read_to_string("/proc/sys/net/ipv6/conf/all/disable_ipv6")
            .is_ok_and(|off| off.trim() == "0")
    } else {
        true
    }
}
