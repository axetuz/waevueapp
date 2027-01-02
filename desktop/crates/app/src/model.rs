//! The state of the app and everything it can do. The interface gets a `View`: names, numbers and texts,
//! never the token, the address of the subscription or a profile.

mod account;
mod settings;

pub use account::{Changes, NewAccount, Profile, confirm_reset, request_code};

use crate::{elevate, programs::Programs, system, words};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    path::PathBuf,
    sync::{Arc, Mutex, MutexGuard, PoisonError},
    time::{Duration, Instant},
};
use tauri::async_runtime::{spawn, spawn_blocking};
use tokio::{
    sync::{Mutex as Turn, Semaphore},
    task::JoinSet,
    time::timeout_at,
};
use waevue_core::{
    api::{self, Challenge, Error, Release, Session, Subscription},
    history::History,
    routes::Draft,
    server::{self, Resolver, candidates},
    settings::{Ipv6, Ping, Settings},
    sha256,
    subscription::{self, Row},
    vault::Vault,
};
use waevue_ipc::{CallError, Core, Phase, Request, Server, Status, Tunnel, call};
use zeroize::Zeroizing;

const SERVERS: &str = "servers";
const EXIT_REFRESH: Duration = Duration::from_secs(30);
/// The same while there is news to come: the tunnel is new, or its server does not answer.
const EXIT_SOON: Duration = Duration::from_secs(4);
/// How often the traffic of the day is written down.
const HISTORY: Duration = Duration::from_secs(60);
/// Between the attempts to connect at the start: the network and the service may come later than the app.
const AT_START: &[u64] = &[0, 5, 10, 20, 30];
/// How often a new version is looked for, as on the phones, and when again after a failure.
const UPDATE_CHECK: Duration = Duration::from_secs(6 * 3600);
const UPDATE_RETRY: Duration = Duration::from_secs(15 * 60);

/// Where the app keeps its files.
pub struct Place {
    pub data: PathBuf,
    /// The folder with the service and the core.
    pub service: PathBuf,
    /// Nothing is installed: the data lie next to the app, the service runs only while the app does.
    pub portable: bool,
}

pub struct App {
    settings_file: PathBuf,
    service_folder: PathBuf,
    portable: bool,
    /// What installs the service. The one of a portable app stays until the app ends.
    helper: Turn<Option<elevate::Helper>>,
    vault: Vault,
    resolver: Resolver,
    programs: Programs,
    model: Mutex<Model>,
    /// Connecting, switching and disconnecting go one after another.
    change: Turn<()>,
    asking: Turn<()>,
}

#[derive(Default)]
struct Model {
    settings: Settings,
    session: Option<Session>,
    /// The server has confirmed the session since the app was started.
    confirmed: bool,
    challenge: Option<Challenge>,
    account: Option<Account>,
    servers: Servers,
    /// Without an account: the countries of the service, nothing to connect to.
    preview: Vec<Entry>,
    /// By `server::id`, as all that is known about single servers.
    pings: HashMap<String, i64>,
    inspected: HashMap<String, Inspection>,
    /// The servers that are being inspected.
    inspecting: HashSet<String>,
    chain_ping: Option<i64>,
    error: Option<String>,
    loading: bool,
    measuring: bool,
    fetched: Option<Instant>,
    /// What connecting is busy with before the service takes over.
    step: Option<&'static str>,
    /// Counts the wishes of the user: an older one gives way.
    wish: u64,
    /// The settings that the running tunnel was made with.
    applied: Option<Settings>,
    /// What the service said last. Empty while there is `trouble` with it.
    status: Status,
    trouble: Option<Trouble>,
    exit: Option<Exit>,
    exit_asked: Option<Instant>,
    /// The answer is on its way.
    exit_asking: bool,
    updates: Updates,
    history: History,
    /// When the history was written down, None when there is nothing new in it.
    history_due: Option<Instant>,
    /// Minutes to add to the time of the world for the one of the user. The page knows them.
    zone: i32,
    /// Whether the system starts the app. None when it cannot.
    autostart: Option<bool>,
}

#[derive(Default)]
struct Updates {
    release: Option<Release>,
    checking: bool,
    /// The server has answered since the app was started.
    checked: bool,
    next: Option<Instant>,
    error: Option<&'static str>,
}

/// The servers as they are stored between runs.
#[derive(Default, Serialize, Deserialize)]
struct Servers {
    /// A hash of the subscription link: the servers of another one are not shown.
    source: String,
    /// Of what was checked last time. The same text is not checked again.
    digest: String,
    rows: Vec<Row>,
    /// The servers that the chosen core does not take, by `server::id`.
    #[serde(default)]
    refused: HashSet<String>,
}

/// One of the servers of a location, ready to be taken.
#[derive(Clone)]
struct Node {
    id: String,
    /// The name and the country of the location.
    name: String,
    code: String,
    profile: Value,
}

impl Node {
    fn all(row: &Row) -> impl Iterator<Item = Node> {
        row.profiles().map(|profile| Node {
            id: server::id(profile),
            name: row.name.clone(),
            code: row.code.clone(),
            profile: profile.clone(),
        })
    }
}

/// What the core has found out about a server.
#[derive(Clone, Serialize, Deserialize)]
struct Inspection {
    ms: i64,
    /// What the sites see.
    ip: String,
    country: String,
    /// Whether addresses of IPv6 can be reached through it.
    ipv6: bool,
}

#[derive(Clone, Copy, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
enum Trouble {
    /// Not asked yet.
    Unknown,
    Absent,
    Untrusted,
    /// The service is of another version than the app.
    Outdated,
}

#[derive(Clone, Serialize)]
struct Account {
    name: String,
    plan: String,
    days: String,
    balance: String,
    used: Option<u64>,
    limit: Option<u64>,
}

#[derive(Clone, Serialize)]
struct Entry {
    name: String,
    code: String,
    ping: Option<i64>,
    /// The chosen core does not take this server.
    refused: bool,
    /// Which of its servers is taken, None is the fastest one.
    node: Option<String>,
    nodes: Vec<NodeEntry>,
}

#[derive(Clone, Serialize)]
struct NodeEntry {
    id: String,
    /// The protocol, the transport and the security.
    method: [String; 3],
    ping: Option<i64>,
    refused: bool,
    inspecting: bool,
    found: Option<Inspection>,
}

#[derive(Clone, Serialize)]
struct Exit {
    ms: i64,
    ip: String,
    country: String,
    /// The interface of another VPN that the tunnel goes through, or "".
    other: String,
    /// Whether addresses of IPv6 go through the tunnel.
    ipv6: bool,
}

#[derive(Serialize)]
pub struct View {
    version: &'static str,
    /// "windows", "macos" or "linux".
    system: &'static str,
    portable: bool,
    update: Update,
    signed_in: bool,
    /// Whether the account outlives the app.
    persistent: bool,
    factor: Option<Factor>,
    account: Option<Account>,
    servers: Vec<Entry>,
    preview: bool,
    chain_ping: Option<i64>,
    settings: Settings,
    /// The running tunnel was made with other settings.
    stale: bool,
    autostart: Option<bool>,
    loading: bool,
    measuring: bool,
    error: Option<String>,
    trouble: Option<Trouble>,
    step: Option<&'static str>,
    status: Status,
    exit: Option<Exit>,
}

#[derive(Serialize)]
struct Update {
    checking: bool,
    checked: bool,
    error: Option<&'static str>,
    /// The new version, empty when there is none.
    version: String,
    notes: String,
    required: bool,
    /// The site that the download is on.
    site: Option<String>,
}

#[derive(Serialize)]
pub struct Factor {
    totp: bool,
    backup: bool,
}

type Outcome<T = ()> = Result<T, String>;

async fn blocking<T: Send + 'static>(work: impl FnOnce() -> T + Send + 'static) -> Outcome<T> {
    spawn_blocking(work)
        .await
        .map_err(|_| "Внутренняя ошибка приложения".into())
}

async fn ask(request: Request, seconds: u64) -> Outcome<Value> {
    call(&request, Duration::from_secs(seconds))
        .await
        .map_err(|e| e.to_string())
}

impl App {
    pub fn open(place: Place) -> Self {
        let settings_file = place.data.join("settings.json");
        let vault = Vault::open(place.data);
        let session = Session::load(&vault);
        let model = Model {
            settings: Settings::load(&settings_file),
            history: read_history(&vault, session.as_ref()),
            autostart: (!place.portable).then(system::is_autostarted),
            session,
            servers: vault
                .read(SERVERS)
                .and_then(|raw| serde_json::from_slice(&raw).ok())
                .unwrap_or_default(),
            trouble: Some(Trouble::Unknown),
            ..Model::default()
        };
        Self {
            settings_file,
            service_folder: place.service,
            portable: place.portable,
            helper: Turn::default(),
            vault,
            resolver: Resolver::default(),
            programs: Programs::default(),
            model: Mutex::new(model),
            change: Turn::default(),
            asking: Turn::default(),
        }
    }

    fn model(&self) -> MutexGuard<'_, Model> {
        self.model.lock().unwrap_or_else(PoisonError::into_inner)
    }

    // --- What the interface shows

    /// Asks the service how the tunnel is.
    pub async fn poll(self: &Arc<Self>) -> Phase {
        // One after another: an older answer that comes later would look like another tunnel.
        let _turn = self.asking.lock().await;
        let answer = call(&Request::Status, Duration::from_secs(4)).await;
        let (status, trouble) = match answer.map(serde_json::from_value::<Status>) {
            Ok(Ok(status)) if status.version == waevue_ipc::VERSION => (status, None),
            Ok(_) => (Status::default(), Some(Trouble::Outdated)),
            Err(CallError::Untrusted) => (Status::default(), Some(Trouble::Untrusted)),
            Err(CallError::Absent) => (Status::default(), Some(Trouble::Absent)),
            // Busy or slow: what was known before still holds.
            Err(_) => return self.model().phase(),
        };
        let mut model = self.model();
        let before = model.running().cloned();
        (model.status, model.trouble) = (status, trouble);
        if model.running() != before.as_ref() {
            model.exit = None;
            model.exit_asked = None;
        }
        match model.phase() {
            Phase::Off | Phase::Failed => model.applied = None,
            // The app was started again and the tunnel was not: what changes from now on is new to it.
            Phase::On if model.applied.is_none() => {
                model.applied = Some(model.settings.clone());
            }
            _ => {}
        }
        self.count(&mut model);
        let new = model.status.uptime < 15 || model.exit.as_ref().is_some_and(|exit| exit.ms <= 0);
        let pause = if new { EXIT_SOON } else { EXIT_REFRESH };
        if model.phase() == Phase::On
            && !model.exit_asking
            && model.exit_asked.is_none_or(|time| time.elapsed() > pause)
        {
            (model.exit_asked, model.exit_asking) = (Some(Instant::now()), true);
            spawn(self.clone().find_exit());
        }
        model.phase()
    }

    /// Adds the traffic of the tunnel to the one of the day.
    fn count(&self, model: &mut Model) {
        if model.session.is_none() {
            return;
        }
        let day = today(model.zone);
        let Status {
            uptime, down, up, ..
        } = model.status;
        if model.history.count(day, uptime, down + up) && model.history_due.is_none() {
            model.history_due = Some(Instant::now() + HISTORY);
        }
        let over = matches!(model.phase(), Phase::Off | Phase::Failed);
        if model
            .history_due
            .is_some_and(|due| over || Instant::now() >= due)
        {
            self.write_history(model);
        }
    }

    fn write_history(&self, model: &mut Model) {
        if model.history_due.take().is_some()
            && let Some(session) = &model.session
            && let Ok(content) = serde_json::to_vec(&model.history)
        {
            let _ = self.vault.write(&history_name(&session.id), &content);
        }
    }

    /// Writes down what is not yet: the account or the app is about to end.
    pub fn save_history(&self) {
        self.write_history(&mut self.model());
    }

    fn load_history(&self, session: &Session) -> History {
        read_history(&self.vault, Some(session))
    }

    /// The bytes of the last weeks by days, the last one is today.
    pub fn history(&self) -> Vec<u64> {
        let model = self.model();
        model.history.days(today(model.zone))
    }

    async fn find_exit(self: Arc<Self>) {
        let running = self.model().running().cloned();
        let info = ask(Request::Info, 12).await.unwrap_or_default();
        let field = |key: &str| info[key].as_str().unwrap_or_default().to_owned();
        let exit = Exit {
            ms: info["ms"].as_i64().unwrap_or(-1),
            ip: field("ip"),
            country: field("country"),
            other: field("other"),
            ipv6: info["ipv6"] == true,
        };
        let mut model = self.model();
        model.exit_asking = false;
        if model.running() == running.as_ref() {
            model.exit = Some(exit);
        }
    }

    pub async fn view(self: &Arc<Self>, zone: i32) -> View {
        self.model().zone = zone.clamp(-16 * 60, 16 * 60);
        self.poll().await;
        let model = self.model();
        let stale = |applied: &Settings| !applied.same_tunnel(&model.settings);
        let preview = model.session.is_none();
        let updates = &model.updates;
        let release = updates.release.as_ref();
        View {
            version: waevue_core::VERSION,
            system: std::env::consts::OS,
            portable: self.portable,
            update: Update {
                checking: updates.checking,
                checked: updates.checked,
                error: updates.error,
                version: release.map(|r| r.version.clone()).unwrap_or_default(),
                notes: release.map(|r| r.notes.clone()).unwrap_or_default(),
                required: release.is_some_and(|r| r.required),
                site: release
                    .and_then(|r| r.url.as_ref()?.host_str())
                    .map(Into::into),
            },
            signed_in: !preview,
            persistent: self.vault.is_persistent(),
            factor: model.challenge.as_ref().map(|c| Factor {
                totp: c.totp,
                backup: c.backup,
            }),
            account: model.account.clone(),
            servers: if preview {
                model.preview.clone()
            } else {
                let rows = model.servers.rows.iter();
                rows.map(|row| model.entry(row)).collect()
            },
            preview,
            chain_ping: model.chain_ping,
            settings: model.settings.clone(),
            stale: model.phase() == Phase::On && model.applied.as_ref().is_some_and(stale),
            autostart: model.autostart,
            loading: model.loading,
            measuring: model.measuring,
            error: model.error.clone(),
            trouble: model.trouble,
            step: model.step,
            status: model.status.clone(),
            exit: model.exit.clone(),
        }
    }

    pub fn is_connected(&self) -> bool {
        !matches!(self.model().phase(), Phase::Off | Phase::Failed)
    }

    // --- Servers

    pub fn refresh_if_due(self: &Arc<Self>) {
        let due = {
            let model = self.model();
            let period = Duration::from_secs(u64::from(model.settings.refresh) * 60);
            !model.loading
                && model.challenge.is_none()
                && model
                    .fetched
                    .is_none_or(|time| !period.is_zero() && time.elapsed() > period)
        };
        if due {
            spawn(self.clone().refresh());
        }
    }

    pub async fn refresh(self: Arc<Self>) {
        let session = {
            let mut model = self.model();
            if model.loading {
                return;
            }
            model.loading = true;
            // Also after a failure the next automatic attempt is a period away.
            model.fetched = Some(Instant::now());
            model.session.clone()
        };
        let result = match session {
            Some(session) => self.load_account(session).await,
            None => self.load_countries().await,
        };
        let mut model = self.model();
        model.loading = false;
        model.error = result.err();
    }

    async fn load_countries(&self) -> Outcome {
        let list = blocking(api::countries)
            .await?
            .map_err(|_| "Не удалось загрузить список стран")?;
        let field = |value: &Value, key: &str| value[key].as_str().unwrap_or_default().to_owned();
        let entries = list.as_array().into_iter().flatten().filter_map(|item| {
            let code = field(item, "code").to_uppercase();
            let name = Some(field(item, "name")).filter(|name| !name.is_empty());
            let name =
                name.or_else(|| waevue_core::country::names(&code).map(|names| names.0.into()))?;
            Some(Entry {
                name,
                code,
                ping: None,
                refused: false,
                node: None,
                nodes: Vec::new(),
            })
        });
        self.model().preview = entries.collect();
        Ok(())
    }

    async fn load_account(self: &Arc<Self>, session: Session) -> Outcome {
        let result = self.load_subscription(session).await;
        let Err(error) = result else { return Ok(()) };
        let (status, revoked) = match &error {
            Failed::Api(Error::Device { .. }) => (0, true),
            Failed::Api(error) => (
                error.status(),
                matches!(error.status(), 401 | 403 | 404 | 409 | 410),
            ),
            Failed::Problem(_) => (0, true),
            Failed::Text(_) => (0, false),
        };
        // The account may not use these servers any more.
        if revoked {
            self.vault.remove(SERVERS);
            self.model().servers = Servers::default();
        }
        if status == 401 && !matches!(&error, Failed::Api(error) if error.code() == "DOWNLOAD") {
            self.forget_account();
        }
        Err(match error {
            Failed::Api(error) => words::refresh(&error),
            Failed::Problem(problem) => words::problem(problem).into(),
            Failed::Text(text) => text,
        })
    }

    async fn load_subscription(self: &Arc<Self>, session: Session) -> Result<(), Failed> {
        let confirmed = self.model().confirmed;
        let (session, data) = blocking(move || {
            let session = if confirmed {
                session
            } else {
                api::verify(&session)?
            };
            let data = api::me(&session)?;
            Ok::<_, Error>((session, data))
        })
        .await??;
        self.show_account(&session, &data);

        let account = session.clone();
        let subscription = blocking(move || Subscription::new(&account, &data)).await??;
        {
            let mut model = self.model();
            model.confirmed = true;
            model.session = Some(session.clone());
            if let Some(account) = &mut model.account {
                (account.used, account.limit) = (subscription.used, subscription.limit);
            }
            if model.servers.source != sha256(subscription.url.as_str()) {
                model.servers = Servers::default();
            }
            model.servers.rows.retain(|row| {
                subscription
                    .countries
                    .iter()
                    .any(|code| code.eq_ignore_ascii_case(&row.code))
            });
        }
        if subscription.countries.is_empty() {
            return Err(Error::new(409, "NO_COUNTRIES").into());
        }

        let hwid = self
            .vault
            .hwid(&api::API, &session.id, &subscription.host());
        let (text, subscription) =
            blocking(move || (subscription.download(hwid.as_deref()), subscription)).await?;
        let text = Zeroizing::new(text?);
        let core = self.model().settings.core;
        let digest = sha256(&format!(
            "{}\n{core:?}\n{}\n{}",
            waevue_core::VERSION,
            subscription.countries.join(","),
            *text
        ));
        {
            let model = self.model();
            if model.servers.digest == digest && !model.servers.rows.is_empty() {
                return Ok(());
            }
        }
        let rows = subscription::rows(&text, &subscription.countries).map_err(Failed::Problem)?;
        // Servers that no core has looked at are checked next time.
        let (refused, digest) = match refused(core, &rows).await {
            Some(refused)
                if (rows.iter().flat_map(Node::all)).all(|node| refused.contains(&node.id)) =>
            {
                return Err(Error::new(422, "UNSUPPORTED").into());
            }
            Some(refused) => (refused, digest),
            None => Default::default(),
        };
        self.model().servers = Servers {
            source: sha256(subscription.url.as_str()),
            digest,
            rows,
            refused,
        };
        self.store_servers()?;

        let app = self.clone();
        spawn_blocking(move || {
            let rows = app.model().servers.rows.clone();
            app.resolver.learn(rows.iter().flat_map(Row::profiles));
        });
        Ok(())
    }

    fn store_servers(&self) -> Outcome {
        let model = self.model();
        let stored = Zeroizing::new(serde_json::to_vec(&model.servers).unwrap_or_default());
        self.vault
            .write(SERVERS, &stored)
            .map_err(|_| "Не удалось сохранить серверы на диске".into())
    }

    /// Asks the chosen core about the servers there are.
    async fn recheck(&self) {
        let (core, rows) = {
            let model = self.model();
            (model.settings.core, model.servers.rows.clone())
        };
        let Some(refused) = refused(core, &rows).await else {
            // The next refresh asks again.
            self.model().servers.digest.clear();
            return;
        };
        {
            let mut model = self.model();
            if model.settings.core != core || model.servers.rows.len() != rows.len() {
                return;
            }
            model.servers.refused = refused;
        }
        let _ = self.store_servers();
    }

    fn show_account(self: &Arc<Self>, session: &Session, data: &Value) {
        let vpn = &data["subscription"];
        let key = vpn["presetKey"].as_str().unwrap_or_default().to_owned();
        let account = Account {
            name: session.label.clone(),
            plan: if vpn.is_null() {
                "Нет тарифа".into()
            } else if key.is_empty() {
                "Подписка".into()
            } else {
                key.clone()
            },
            days: vpn["expireAt"].as_str().map_or("-".into(), |end| {
                api::remaining(end, time::OffsetDateTime::now_utc())
            }),
            balance: api::money(&data["user"]["balance"]),
            used: None,
            limit: None,
        };
        let no_balance = account.balance == "-";
        let known = self.model().account.replace(account);
        if no_balance {
            if let (Some(known), Some(account)) = (&known, &mut self.model().account) {
                account.balance.clone_from(&known.balance);
            }
            let (app, session) = (self.clone(), session.clone());
            spawn_blocking(move || {
                if let Ok(balance) = api::balance(&session)
                    && let Some(account) = &mut app.model().account
                {
                    account.balance = balance;
                }
            });
        }
        if key.is_empty() {
            return;
        }
        // The name of the plan is asked for once; until it comes the key stands in its place.
        let plan = known
            .map(|account| account.plan)
            .filter(|plan| *plan != key && !plan.is_empty());
        if let (Some(plan), Some(account)) = (plan, &mut self.model().account) {
            account.plan = plan;
            return;
        }
        let (app, session) = (self.clone(), session.clone());
        spawn_blocking(move || {
            if let Ok(plan) = api::plan_name(&session, &key)
                && let Some(account) = &mut app.model().account
            {
                account.plan = plan;
            }
        });
    }

    /// Measures all servers and the chain, in the way that the user has chosen.
    pub async fn measure(self: &Arc<Self>) -> Outcome {
        if let Err(text) = self.ensure_service().await {
            self.model().error = Some(text);
            return Ok(());
        }
        let (nodes, chain, core, ping) = {
            let mut model = self.model();
            let nodes = model.accepted();
            if model.measuring || nodes.is_empty() {
                return Ok(());
            }
            model.measuring = true;
            model.pings.clear();
            model.chain_ping = None;
            let chain = model.hops();
            (nodes, chain, model.settings.core, model.settings.ping)
        };
        let places = Arc::new(Semaphore::new(match ping {
            Ping::Proxy => 4,
            Ping::Each => 1,
            Ping::Direct => 8,
        }));
        let direct = ping == Ping::Direct;
        let mut tasks = JoinSet::new();
        for node in nodes {
            let (app, places) = (self.clone(), places.clone());
            tasks.spawn(async move {
                let _place = places.acquire_owned().await;
                let ms = match app.prepare(&node).await? {
                    Some(profile) => probe(core, &profile, direct).await?,
                    None => -1,
                };
                app.model().pings.insert(node.id, ms);
                Ok(())
            });
        }
        if let Ok(hops) = chain {
            let (app, places) = (self.clone(), places.clone());
            tasks.spawn(async move {
                let _place = places.acquire_owned().await;
                let ms = match app.chain(&hops).await {
                    Ok(profile) => probe(core, &profile, direct).await?,
                    Err(_) => -1,
                };
                app.model().chain_ping = Some(ms);
                Ok(())
            });
        }
        let mut result = Ok(());
        while let Some(done) = tasks.join_next().await {
            result = result.and(done.unwrap_or(Ok(())));
        }
        self.model().measuring = false;
        result
    }

    /// Finds out what the servers of a location are good for, also those that are not taken now.
    pub async fn inspect(self: &Arc<Self>, name: String) -> Outcome {
        self.ensure_service().await?;
        let (core, nodes) = {
            let mut model = self.model();
            let mut nodes: Vec<Node> = Node::all(model.row(&name)?).collect();
            nodes.retain(|node| {
                !model.servers.refused.contains(&node.id)
                    && model.inspecting.insert(node.id.clone())
            });
            (model.settings.core, nodes)
        };
        let places = Arc::new(Semaphore::new(3));
        let mut tasks = JoinSet::new();
        for node in nodes {
            let (app, places) = (self.clone(), places.clone());
            tasks.spawn(async move {
                let _place = places.acquire_owned().await;
                let found = app.look_at(core, &node).await;
                let mut model = app.model();
                model.inspecting.remove(&node.id);
                let found = found?;
                // The numbers in the list are all measured in one way.
                if model.settings.ping != Ping::Direct {
                    model.pings.insert(node.id.clone(), found.ms);
                }
                model.inspected.insert(node.id, found);
                Ok(())
            });
        }
        let mut result = Ok(());
        while let Some(done) = tasks.join_next().await {
            result = result.and(done.unwrap_or(Ok(())));
        }
        result
    }

    async fn look_at(self: &Arc<Self>, core: Core, node: &Node) -> Outcome<Inspection> {
        let Some(profile) = self.prepare(node).await? else {
            return Ok(Inspection {
                ms: -1,
                ip: String::new(),
                country: String::new(),
                ipv6: false,
            });
        };
        let found = ask(Request::Inspect { core, profile }, 40).await?;
        serde_json::from_value(found).map_err(|_| "Служба прислала неверный ответ".into())
    }

    async fn prepare(self: &Arc<Self>, node: &Node) -> Outcome<Option<Value>> {
        let (app, profile) = (self.clone(), node.profile.clone());
        blocking(move || app.resolver.prepare(&profile)).await
    }

    /// The profile of servers one after another, the entry first.
    async fn chain(self: &Arc<Self>, hops: &[Node]) -> Outcome<Value> {
        let mut outbounds = Vec::new();
        for node in hops {
            let mut profile = self.prepare(node).await?.ok_or_else(|| {
                format!(
                    "Адрес сервера «{}» не найден. Проверьте интернет или уберите его из цепочки.",
                    node.name
                )
            })?;
            outbounds.push(profile["outbounds"][0].take());
        }
        Ok(json!({ "chain": true, "outbounds": outbounds }))
    }

    // --- The tunnel

    pub async fn toggle(self: &Arc<Self>) -> Outcome {
        if self.is_connected() {
            self.disconnect().await
        } else {
            self.connect().await
        }
    }

    /// Connects, or takes a running tunnel over to the server that is chosen now.
    pub async fn connect(self: &Arc<Self>) -> Outcome {
        self.raise(false, true, None).await
    }

    /// Makes the running tunnel anew, with the settings as they are now.
    pub async fn reconnect(self: &Arc<Self>) -> Outcome {
        self.raise(true, true, None).await
    }

    /// Connects by itself after the start. The user goes first: any wish of theirs ends the attempts.
    pub async fn connect_at_start(self: Arc<Self>) {
        for pause in AT_START {
            let wish = self.model().wish;
            tokio::time::sleep(Duration::from_secs(*pause)).await;
            {
                let model = self.model();
                if model.wish != wish || model.session.is_none() || !model.settings.connect {
                    return;
                }
            }
            // The service of an installed app comes by itself; the one of a portable app has to be asked for.
            let found = self.poll().await != Phase::Off;
            if found || self.raise(false, self.portable, None).await.is_ok() {
                return;
            }
        }
    }

    /// `ask` tells whether the system may ask the user for the rights to start the service. `within` is the
    /// location that the automatic choice is made in, if not in all of them.
    async fn raise(self: &Arc<Self>, anew: bool, ask: bool, within: Option<&str>) -> Outcome {
        self.model().error = None;
        let wish = self.new_wish();
        let result = if ask {
            self.ensure_service().await
        } else {
            Ok(())
        };
        let result = match result {
            Ok(()) => self.reach(wish, anew, within).await,
            Err(text) => Err(text),
        };
        {
            let mut model = self.model();
            model.step = None;
            if let Err(text) = &result {
                model.error = Some(text.clone());
            }
        }
        self.poll().await;
        result
    }

    pub async fn disconnect(self: &Arc<Self>) -> Outcome {
        self.new_wish();
        let _turn = self.change.lock().await;
        self.model().error = None;
        let result = ask(Request::Disconnect, 30).await;
        self.poll().await;
        result.map(|_| ())
    }

    fn new_wish(&self) -> u64 {
        let mut model = self.model();
        model.wish += 1;
        model.wish
    }

    /// Chooses a server; a running tunnel goes over to it at once.
    pub async fn select(self: &Arc<Self>, name: Option<String>) -> Outcome {
        if let Some(name) = &name {
            self.model().usable(name)?;
        }
        self.edit(|settings| {
            (settings.server, settings.chained) = (name, false);
            Ok(())
        })?;
        self.follow().await
    }

    async fn reach(self: &Arc<Self>, wish: u64, anew: bool, within: Option<&str>) -> Outcome {
        let _turn = self.change.lock().await;
        self.poll().await;
        let (settings, mut nodes, running) = {
            let mut model = self.model();
            match model.trouble {
                None => {}
                Some(Trouble::Untrusted) => return Err(CallError::Untrusted.to_string()),
                Some(_) => return Err(CallError::Absent.to_string()),
            }
            if model.servers.rows.is_empty() {
                return Err("Нет серверов. Обновите список.".into());
            }
            model.step = Some("Выбираем сервер…");
            let running = (model.phase() == Phase::On).then_some(model.status.core);
            (model.settings.clone(), model.accepted(), running)
        };
        if let Some(name) = within {
            nodes.retain(|node| node.name == name);
        }
        let (server, profile) = self.target(&settings, nodes).await?;
        let is_current = || self.model().wish == wish;
        if !is_current() {
            return Ok(());
        }
        // Another core is another program: the tunnel cannot go over to it.
        let anew = anew || running.is_some_and(|core| core != settings.core);
        if running.is_some() && !anew {
            self.model().step = Some("Меняем сервер…");
            return ask(Request::Switch { server, profile }, 20)
                .await
                .map(|_| ());
        }
        self.model().step = Some("Подключаемся…");
        let tunnel = Tunnel {
            core: settings.core,
            server,
            profile,
            routes: routes(&settings).await?,
            dns: settings.dns_servers(),
            ads: settings.ads,
            strict: settings.strict,
            mtu: settings.mtu,
            apps: settings.apps.clone(),
            auto_ipv6: settings.ipv6 == Ipv6::Auto,
        };
        if !is_current() {
            return Ok(());
        }
        if running.is_some() {
            ask(Request::Disconnect, 30).await?;
        }
        ask(Request::Connect(Box::new(tunnel)), 70).await?;
        self.model().applied = Some(settings);
        Ok(())
    }

    /// What the user wants to go through: the chain, a server, or the fastest one.
    async fn target(
        self: &Arc<Self>,
        settings: &Settings,
        nodes: Vec<Node>,
    ) -> Outcome<(Server, Value)> {
        if settings.chained {
            let hops = self.model().hops()?;
            let profile = self.chain(&hops).await?;
            let join = |part: fn(&Node) -> &str, by| {
                let parts: Vec<_> = hops.iter().map(part).collect();
                parts.join(by)
            };
            let server = Server {
                name: join(|node| &node.name, " → "),
                code: hops.last().map(|n| n.code.clone()).unwrap_or_default(),
                node: join(|node| &node.id, " "),
            };
            return Ok((server, profile));
        }
        let (node, profile) = match &settings.server {
            Some(name) => {
                let mut nodes = self.model().usable(name)?;
                let found = match nodes.len() {
                    1 => None,
                    _ => self.fastest(settings.core, &nodes).await?,
                };
                if let Some(found) = found {
                    found
                } else {
                    let node = nodes.swap_remove(0);
                    let profile = self.prepare(&node).await?.ok_or(
                        "Адрес сервера не найден. Проверьте интернет или выберите другой сервер.",
                    )?;
                    (node, profile)
                }
            }
            None => self
                .fastest(settings.core, &nodes)
                .await?
                .ok_or("Ни один сервер не ответил. Проверьте интернет.")?,
        };
        let server = Server {
            name: node.name,
            code: node.code,
            node: node.id,
        };
        Ok((server, profile))
    }

    /// The fastest of the first three servers that answer. After nine seconds no more are waited for, and a
    /// second after the first answer neither: whoever is slower than that is not the fastest.
    async fn fastest(
        self: &Arc<Self>,
        core: Core,
        nodes: &[Node],
    ) -> Outcome<Option<(Node, Value)>> {
        let order = {
            let model = self.model();
            let list: Vec<_> = nodes
                .iter()
                .map(|node| (model.pings.get(&node.id).copied(), &node.profile))
                .collect();
            candidates(&list)
        };
        let places = Arc::new(Semaphore::new(3));
        let mut tasks = JoinSet::new();
        for i in order {
            let (app, node, places) = (self.clone(), nodes[i].clone(), places.clone());
            tasks.spawn(async move {
                let _place = places.acquire_owned().await;
                let profile = app.prepare(&node).await?;
                let ms = match &profile {
                    Some(profile) => probe(core, profile, false).await?,
                    None => -1,
                };
                let mut model = app.model();
                // The numbers in the list are all measured in one way.
                if model.settings.ping != Ping::Direct {
                    model.pings.insert(node.id.clone(), ms);
                }
                Ok::<_, String>((ms, node, profile))
            });
        }
        let after = |seconds| tokio::time::Instant::now() + Duration::from_secs(seconds);
        let mut deadline = after(9);
        let mut good: Vec<(i64, Node, Value)> = Vec::new();
        while good.len() < 3
            && let Ok(Some(done)) = timeout_at(deadline, tasks.join_next()).await
        {
            if let Ok(Ok((ms, node, Some(profile)))) = done
                && ms > 0
            {
                good.push((ms, node, profile));
                deadline = deadline.min(after(1));
            }
        }
        Ok(good
            .into_iter()
            .min_by_key(|server| server.0)
            .map(|(_, node, profile)| (node, profile)))
    }

    /// Sees to it that a service of this version runs. Does nothing when there is one.
    async fn ensure_service(self: &Arc<Self>) -> Outcome {
        self.poll().await;
        if !matches!(
            self.model().trouble,
            Some(Trouble::Absent | Trouble::Outdated)
        ) {
            return Ok(());
        }
        self.model().step = Some("Запускаем службу…");
        let result = self.start_service().await;
        self.model().step = None;
        if result.is_ok() {
            // Without a service nobody could tell which servers the core takes.
            self.recheck().await;
        }
        result
    }

    async fn start_service(self: &Arc<Self>) -> Outcome {
        let mut place = self
            .helper
            .try_lock()
            .map_err(|_| "Подтвердите запрос системы")?;
        let (folder, portable) = (self.service_folder.clone(), self.portable);
        // On Windows this waits for the consent.
        let mut helper = blocking(move || elevate::start(&folder, portable)).await??;
        // Ten seconds for the service, after a time for typing the password.
        let (mut asking, mut answering) = (1200, 40);
        while asking > 0 && answering > 0 {
            let done = helper.result().transpose()?.is_some();
            if done || portable {
                self.poll().await;
                if self.model().trouble.is_none() {
                    *place = Some(helper);
                    return Ok(());
                }
            }
            if done {
                answering -= 1;
            } else {
                asking -= 1;
            }
            tokio::time::sleep(Duration::from_millis(250)).await;
        }
        Err(if portable {
            "Служба не отвечает. Перезапустите Waevue."
        } else {
            "Служба не отвечает. Перезагрузите компьютер."
        }
        .into())
    }

    // --- A new version

    pub fn check_updates_if_due(self: &Arc<Self>) {
        let due = {
            let model = self.model();
            model.settings.updates && model.updates.next.is_none_or(|time| Instant::now() >= time)
        };
        if due {
            spawn(self.clone().check_updates());
        }
    }

    pub async fn check_updates(self: Arc<Self>) {
        {
            let updates = &mut self.model().updates;
            if updates.checking {
                return;
            }
            updates.checking = true;
            updates.next = Some(Instant::now() + UPDATE_RETRY);
            updates.error = None;
        }
        let answer = blocking(|| api::update(std::env::consts::OS, waevue_core::VERSION)).await;
        let updates = &mut self.model().updates;
        updates.checking = false;
        if let Ok(Ok(release)) = answer {
            updates.release = release;
            updates.checked = true;
            updates.next = Some(Instant::now() + UPDATE_CHECK);
        } else {
            updates.error = Some("Не удалось проверить обновления. Повторите позже.");
        }
    }

    /// Opens the download in the browser. The app does not run it: nothing but the browser and the system
    /// could tell where the file is from, the installers have no signature.
    pub async fn download_update(&self) -> Outcome {
        let url = {
            let model = self.model();
            let release = model.updates.release.as_ref();
            release.and_then(|release| release.url.clone())
        };
        let url = url.ok_or("Ссылка на обновление недоступна")?;
        blocking(move || system::open_page(url.as_str())).await?
    }
}

enum Failed {
    Api(Error),
    Problem(subscription::Problem),
    Text(String),
}

impl From<Error> for Failed {
    fn from(error: Error) -> Self {
        Failed::Api(error)
    }
}

impl From<String> for Failed {
    fn from(text: String) -> Self {
        Failed::Text(text)
    }
}

impl Model {
    fn phase(&self) -> Phase {
        self.status.phase
    }

    /// The server that the tunnel goes through.
    fn running(&self) -> Option<&Server> {
        self.status.server.as_ref()
    }

    fn row(&self, name: &str) -> Outcome<&Row> {
        let row = self.servers.rows.iter().find(|row| row.name == name);
        row.ok_or_else(|| format!("Сервера «{name}» больше нет в списке. Выберите другой."))
    }

    /// The servers of a location to take one from: the one that the user has chosen, if it is still there
    /// and the core takes it, or all that the core takes.
    fn nodes(&self, row: &Row) -> Vec<Node> {
        let mut nodes: Vec<Node> = Node::all(row)
            .filter(|node| !self.servers.refused.contains(&node.id))
            .collect();
        if let Some(chosen) = self.settings.nodes.get(&row.name)
            && let Some(i) = nodes.iter().position(|node| node.id == *chosen)
        {
            nodes = vec![nodes.swap_remove(i)];
        }
        nodes
    }

    /// All servers that may be taken.
    fn accepted(&self) -> Vec<Node> {
        let rows = self.servers.rows.iter();
        rows.flat_map(|row| self.nodes(row)).collect()
    }

    /// The servers of a location that may be taken, at least one.
    fn usable(&self, name: &str) -> Outcome<Vec<Node>> {
        let nodes = self.nodes(self.row(name)?);
        if nodes.is_empty() {
            return Err(format!(
                "Выбранное ядро не поддерживает сервер «{name}». Выберите другой сервер или ядро."
            ));
        }
        Ok(nodes)
    }

    /// The ping of the server that answers first, -1 when none does, None when nobody has asked.
    fn ping(&self, nodes: &[Node]) -> Option<i64> {
        let pings = || nodes.iter().filter_map(|node| self.pings.get(&node.id));
        let best = pings().filter(|ms| **ms > 0).min();
        best.or_else(|| pings().next()).copied()
    }

    /// A location as the page shows it.
    fn entry(&self, row: &Row) -> Entry {
        let taken = self.nodes(row);
        let chosen = self.settings.nodes.get(&row.name);
        let entry = |node: Node| NodeEntry {
            method: server::method(&node.profile),
            ping: self.pings.get(&node.id).copied(),
            refused: self.servers.refused.contains(&node.id),
            inspecting: self.inspecting.contains(&node.id),
            found: self.inspected.get(&node.id).cloned(),
            id: node.id,
        };
        Entry {
            name: row.name.clone(),
            code: row.code.clone(),
            ping: self.ping(&taken),
            refused: taken.is_empty(),
            node: chosen
                .filter(|id| taken.iter().any(|node| node.id == **id))
                .cloned(),
            nodes: Node::all(row).map(entry).collect(),
        }
    }

    /// The servers of the chain, the entry first. Of a location it is the one that was the fastest when
    /// they were measured: how fast it is behind other servers is not known anyway.
    fn hops(&self) -> Outcome<Vec<Node>> {
        if self.settings.chain.len() < 2 {
            return Err("Сначала соберите цепочку серверов".into());
        }
        self.settings
            .chain
            .iter()
            .map(|name| {
                let mut nodes = self.usable(name)?;
                nodes.sort_by_key(|node| match self.pings.get(&node.id) {
                    Some(ms) if *ms > 0 => *ms,
                    Some(_) => i64::MAX,
                    None => i64::MAX - 1,
                });
                Ok(nodes.swap_remove(0))
            })
            .collect()
    }
}

/// The day of the user, counted from 1970.
fn today(zone: i32) -> i32 {
    let minutes = time::OffsetDateTime::now_utc().unix_timestamp() / 60 + i64::from(zone);
    minutes.div_euclid(24 * 60) as i32
}

/// Each account has a file of its own, which does not say whose it is.
fn history_name(id: &str) -> String {
    format!("traffic-{}", &sha256(id)[..16])
}

fn read_history(vault: &Vault, session: Option<&Session>) -> History {
    session
        .and_then(|session| vault.read(&history_name(&session.id)))
        .and_then(|raw| serde_json::from_slice(&raw).ok())
        .unwrap_or_default()
}

/// The ping through a server or, `direct`, to it. -1 when it does not answer.
async fn probe(core: Core, profile: &Value, direct: bool) -> Outcome<i64> {
    let profile = profile.clone();
    let request = Request::Probe {
        core,
        profile,
        direct,
    };
    Ok(ask(request, 20).await?.as_i64().unwrap_or(-1))
}

/// The servers that the core does not take. None when there is nobody to ask.
async fn refused(core: Core, rows: &[Row]) -> Option<HashSet<String>> {
    let all = || rows.iter().flat_map(Row::profiles);
    let profiles: Vec<Value> = all()
        .map(|profile| Resolver::sample(profile).unwrap_or_else(|| json!({})))
        .collect();
    let answer = ask(Request::Check { core, profiles }, 60).await.ok()?;
    let accepted: Vec<bool> = serde_json::from_value(answer).ok()?;
    let mut accepted = accepted.into_iter();
    let refused = all().filter(|_| accepted.next() != Some(true));
    Some(refused.map(server::id).collect())
}

/// The routing document of the settings, checked by the core.
async fn routes(settings: &Settings) -> Outcome<Value> {
    let draft = Draft::new(settings)?;
    let rules = draft.all();
    let kinds: Vec<i64> = if rules.is_empty() {
        Vec::new()
    } else {
        serde_json::from_value(ask(Request::Rules { rules }, 20).await?)
            .map_err(|_| "Служба прислала неверный ответ")?
    };
    draft.finish(settings, &kinds)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A location with servers at these ports.
    fn location(name: &str, ports: &[u16]) -> Row {
        let mut profiles = ports.iter().map(|port| {
            json!({ "outbounds": [{ "protocol": "vless", "settings": { "vnext": [{ "address": "a.example.org", "port": port }] },
                "streamSettings": { "network": "xhttp", "security": "reality" } }] })
        });
        Row {
            name: name.into(),
            code: "DE".into(),
            profile: profiles.next().unwrap(),
            others: profiles.collect(),
        }
    }

    #[test]
    fn servers_of_a_location() {
        let row = location("Берлин", &[1, 2, 3]);
        let ids: Vec<String> = row.profiles().map(server::id).collect();
        let mut model = Model::default();
        model.servers.rows = vec![row.clone(), location("Париж", &[4])];
        let taken = |model: &Model| -> Vec<usize> {
            let nodes = model.usable("Берлин").unwrap_or_default();
            let place = |node: &Node| ids.iter().position(|id| *id == node.id).unwrap();
            nodes.iter().map(place).collect()
        };
        assert_eq!(taken(&model), [0, 1, 2]);
        assert_eq!(model.accepted().len(), 4);
        assert!(model.entry(&row).ping.is_none() && model.usable("Рим").is_err());

        // The location is as fast as its fastest server, and a chain goes through that one.
        for (id, ms) in ids.iter().zip([90, -1, 40]) {
            model.pings.insert(id.clone(), ms);
        }
        model.settings.chain = vec!["Париж".into(), "Берлин".into()];
        let entry = model.entry(&row);
        assert!(entry.ping == Some(40) && entry.node.is_none() && !entry.refused);
        assert_eq!(entry.nodes[1].method, ["vless", "xhttp", "reality"]);
        assert_eq!(model.hops().unwrap()[1].id, ids[2]);

        // The choice of the user, which gives way when the core does not take it or it is gone.
        model.settings.nodes.insert("Берлин".into(), ids[1].clone());
        let entry = model.entry(&row);
        assert!(entry.ping == Some(-1) && entry.node.as_ref() == Some(&ids[1]));
        assert_eq!(taken(&model), [1]);
        model.servers.refused.insert(ids[1].clone());
        assert_eq!(taken(&model), [0, 2]);
        let entry = model.entry(&row);
        assert!(entry.node.is_none() && entry.nodes[1].refused && !entry.refused);
        model.settings.nodes.insert("Берлин".into(), "gone".into());
        assert_eq!(taken(&model), [0, 2]);

        model.servers.refused.extend(ids.iter().cloned());
        assert!(model.usable("Берлин").is_err() && model.entry(&row).refused);
        assert_eq!(model.accepted().len(), 1);
    }

    /// A portable app without a service of its own version starts one. WAEVUE_TEST_PORTABLE is its folder.
    #[tokio::test(flavor = "multi_thread")]
    #[ignore = "needs the rights to start a service"]
    async fn portable_service() {
        let folder = PathBuf::from(std::env::var("WAEVUE_TEST_PORTABLE").unwrap());
        let app = Arc::new(App::open(Place {
            data: folder.join("data"),
            service: folder,
            portable: true,
        }));
        app.poll().await;
        assert!(matches!(
            app.model().trouble,
            Some(Trouble::Absent | Trouble::Outdated)
        ));
        // The second time there is nothing left to do.
        for _ in 0..2 {
            app.ensure_service().await.unwrap();
            assert!(app.model().trouble.is_none() && app.model().step.is_none());
        }
    }

    /// The app with a running service and real servers: automatic choice, another server, the end.
    /// WAEVUE_TEST_PROFILES is the file for tests/tunnel.py.
    #[tokio::test(flavor = "multi_thread")]
    #[ignore = "needs the service with the rights to make a tunnel"]
    async fn tunnel() {
        let profiles = std::fs::read(std::env::var("WAEVUE_TEST_PROFILES").unwrap()).unwrap();
        let profiles: Vec<Value> = serde_json::from_slice(&profiles).unwrap();
        let mut dead = profiles[0].clone();
        dead["outbounds"][0]["settings"]["vnext"][0]["port"] = json!(9);
        let row = |name: &str, code: &str, profiles: &[&Value]| Row {
            name: name.into(),
            code: code.into(),
            profile: profiles[0].clone(),
            others: profiles[1..].iter().map(|p| (*p).clone()).collect(),
        };
        let rows = vec![
            row("Dead", "FR", &[&dead]),
            row("One", "DE", &[&profiles[0]]),
            row("Two", "FI", &[&profiles[1]]),
            row("All", "SE", &[&dead, &profiles[0], &profiles[1]]),
        ];
        let [dead, one, two] = [&dead, &profiles[0], &profiles[1]].map(server::id);
        let cores = match std::env::var("WAEVUE_TEST_CORE").as_deref() {
            Ok("mihomo") => [Core::Mihomo, Core::Xray],
            _ => [Core::Xray, Core::Mihomo],
        };
        for core in cores {
            assert_eq!(refused(core, &rows).await, Some(HashSet::new()));
        }

        let folder = std::env::temp_dir().join(format!("waevue-app-{}", std::process::id()));
        let app = Arc::new(App::open(Place {
            data: folder.clone(),
            service: folder.clone(),
            portable: false,
        }));
        app.model().servers.rows = rows;
        app.model().settings.core = cores[0];
        let running = async || app.view(0).await.status.server.unwrap().name;
        let node = async || app.view(0).await.status.server.unwrap().node;
        let exit = async || {
            for _ in 0..60 {
                if let Some(exit) = app.view(0).await.exit {
                    assert!(exit.ms > 0 && !exit.ip.is_empty(), "{}", exit.ms);
                    return;
                }
                tokio::time::sleep(Duration::from_millis(250)).await;
            }
            panic!("the exit is not known");
        };
        let change = async |changes: Value| {
            let changes = changes.as_object().unwrap().clone();
            app.change(changes).await.unwrap();
        };

        app.connect().await.unwrap();
        let view = app.view(0).await;
        let first = view.status.server.unwrap().name;
        assert!(
            view.status.phase == Phase::On && first != "Dead" && view.step.is_none(),
            "{first}"
        );
        exit().await;

        let other = if first == "One" { "Two" } else { "One" };
        app.select(Some(other.into())).await.unwrap();
        assert_eq!(running().await, other);

        // A location with several servers: one that answers, the one that is chosen, what they can do.
        app.select(Some("All".into())).await.unwrap();
        assert!(running().await == "All" && node().await != dead);
        for id in [&two, &one] {
            app.choose_node("All".into(), Some(id.clone()))
                .await
                .unwrap();
            assert_eq!(node().await, *id);
        }
        exit().await;
        app.inspect("All".into()).await.unwrap();
        {
            let model = app.model();
            let found = |id| &model.inspected[id];
            assert!(found(&one).ms > 0 && !found(&one).ip.is_empty() && found(&two).ms > 0);
            assert!(found(&dead).ms == -1 && model.inspecting.is_empty());
        }
        let unknown = app.choose_node("All".into(), Some("unknown".into()));
        assert!(unknown.await.is_err() && node().await == one);

        // One after another, and what goes through them.
        let chain = |names: &[&str]| names.iter().map(|name| name.to_string()).collect();
        app.set_chain(chain(&["One", "Two"])).await.unwrap();
        assert_eq!(running().await, "One → Two");
        exit().await;
        app.measure().await.unwrap();
        {
            let model = app.model();
            assert!(model.pings[&dead] == -1 && model.pings[&one] > 0);
            assert!(model.chain_ping.is_some_and(|ms| ms > 0));
        }
        let apps = app.apps().await.unwrap();
        assert!(
            apps.as_array()
                .unwrap()
                .iter()
                .all(|app| app["name"].is_string())
        );

        // The tunnel keeps its settings until it is made anew, also when that takes the other core.
        change(json!({ "mtu": 1280 })).await;
        assert!(app.view(0).await.stale);
        change(json!({ "mtu": 1400 })).await;
        assert!(!app.view(0).await.stale);
        change(json!({ "core": cores[1] })).await;
        let view = app.view(0).await;
        assert!(view.stale && view.status.core == cores[0]);
        app.reconnect().await.unwrap();
        let view = app.view(0).await;
        assert!(!view.stale && view.status.core == cores[1] && view.status.phase == Phase::On);
        exit().await;
        app.delete_chain().await.unwrap();
        assert!(app.poll().await == Phase::Off);

        // Whoever changes their mind while a server is being chosen does not end up connected.
        app.model().settings.server = None;
        let (connecting, ()) = tokio::join!(app.connect(), async {
            tokio::time::sleep(Duration::from_millis(30)).await;
            app.disconnect().await.unwrap();
        });
        connecting.unwrap();
        assert!(app.poll().await == Phase::Off);
        let _ = std::fs::remove_dir_all(folder);
    }
}
