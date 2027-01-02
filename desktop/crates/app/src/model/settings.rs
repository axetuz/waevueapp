//! What the user chooses: the settings, the rules, the chain of servers and what single programs may do.

use super::{App, Node, Outcome, ask};
use crate::{model::account::data_url, programs, system};
use serde_json::{Map, Value, json};
use std::{collections::HashSet, sync::Arc};
use waevue_core::{
    routes::{typed, verdict},
    settings::{Group, Settings},
};
use waevue_ipc::{AppRule, Phase, Request};

/// What the page may change as it is. The choice of servers, the rules and the programs have commands of their own.
const OPEN: &[&str] = &[
    "strict",
    "ads",
    "mask",
    "ipv6",
    "dns",
    "servers",
    "core",
    "mtu",
    "ping",
    "refresh",
    "connect",
    "close",
    "hidden",
    "animations",
    "waves",
    "waves_speed",
    "updates",
];

fn merge(settings: &Settings, changes: &Map<String, Value>) -> Outcome<Settings> {
    let mut new = serde_json::to_value(settings).map_err(|e| e.to_string())?;
    for (name, value) in changes {
        if !OPEN.contains(&name.as_str()) {
            return Err(format!("Неизвестная настройка «{name}»"));
        }
        new[name] = value.clone();
    }
    let mut new: Settings =
        serde_json::from_value(new).map_err(|_| "Неверное значение настройки")?;
    new.clean()?;
    Ok(new)
}

impl App {
    /// Changes the settings and writes them down. When either does not work out, they stay as they were.
    pub(super) fn edit<T>(&self, change: impl FnOnce(&mut Settings) -> Outcome<T>) -> Outcome<T> {
        let mut model = self.model();
        let mut settings = model.settings.clone();
        let result = change(&mut settings)?;
        if settings != model.settings {
            settings
                .store(&self.settings_file)
                .map_err(|e| format!("Настройки не сохранены: {e}"))?;
            model.settings = settings;
        }
        Ok(result)
    }

    pub fn settings(&self) -> Settings {
        self.model().settings.clone()
    }

    /// Changes the settings that are named. A running tunnel goes on with the old ones, see `View::stale`.
    pub async fn change(self: &Arc<Self>, changes: Map<String, Value>) -> Outcome {
        let old = self.settings();
        let new = merge(&old, &changes)?;
        self.edit(|settings| {
            *settings = merge(settings, &changes)?;
            Ok(())
        })?;
        if new.core != old.core {
            self.recheck().await;
        }
        Ok(())
    }

    /// Adds rules to a group, or puts them in the place of one.
    pub async fn place_rules(&self, group: Group, text: &str, instead: Option<String>) -> Outcome {
        let rules = typed(text)?;
        // The core knows what a rule is. Without the service they are checked when connecting.
        if self.model().trouble.is_none() {
            let ready = rules.iter().map(|rule| rule.ready.clone()).collect();
            let kinds = ask(Request::Rules { rules: ready }, 20).await?;
            let kinds: Vec<i64> =
                serde_json::from_value(kinds).map_err(|_| "Служба прислала неверный ответ")?;
            for (i, rule) in rules.iter().enumerate() {
                verdict(&rule.shown, kinds.get(i).copied().unwrap_or_default())?;
            }
        }
        self.edit(|settings| settings.rules.place(group, rules, instead.as_deref()))
    }

    pub fn remove_rule(&self, group: Group, rule: &str) -> Outcome {
        self.edit(|settings| {
            settings.rules.remove(group, rule);
            Ok(())
        })
    }

    // --- The chain of servers

    /// Takes the servers as the chain and goes through it from now on.
    pub async fn set_chain(self: &Arc<Self>, names: Vec<String>) -> Outcome {
        {
            let model = self.model();
            for name in &names {
                model.usable(name)?;
            }
        }
        let known: Vec<String> = {
            let model = self.model();
            let rows = model.servers.rows.iter();
            rows.map(|row| row.name.clone()).collect()
        };
        let known: Vec<&str> = known.iter().map(String::as_str).collect();
        self.edit(|settings| settings.set_chain(names, &known))?;
        self.model().chain_ping = None;
        self.follow().await
    }

    pub async fn choose_chain(self: &Arc<Self>) -> Outcome {
        self.edit(|settings| {
            if settings.chain.len() < 2 {
                return Err("Сначала соберите цепочку серверов".into());
            }
            settings.chained = true;
            Ok(())
        })?;
        self.follow().await
    }

    /// The tunnel ends if it goes through the chain: nobody has said which server is to come instead.
    pub async fn delete_chain(self: &Arc<Self>) -> Outcome {
        let chained = self.edit(|settings| {
            settings.chain.clear();
            Ok(std::mem::take(&mut settings.chained))
        })?;
        self.model().chain_ping = None;
        if chained && self.is_connected() {
            self.disconnect().await?;
        }
        Ok(())
    }

    /// Takes one of the servers of a location from now on, or with None the fastest. A tunnel through the
    /// location goes over to it at once.
    pub async fn choose_node(self: &Arc<Self>, name: String, node: Option<String>) -> Outcome {
        {
            let model = self.model();
            let row = model.row(&name)?;
            if let Some(id) = &node {
                if !Node::all(row).any(|node| node.id == *id) {
                    return Err("Этого сервера больше нет в локации. Выберите другой.".into());
                }
                if model.servers.refused.contains(id) {
                    return Err("Выбранное ядро не поддерживает этот сервер".into());
                }
            }
        }
        self.edit(|settings| {
            match &node {
                Some(id) => settings.nodes.insert(name.clone(), id.clone()),
                None => settings.nodes.remove(&name),
            };
            Ok(())
        })?;
        let (chained, concerned) = {
            let mut model = self.model();
            if model.settings.chain.contains(&name) {
                model.chain_ping = None;
            }
            let running = model.running();
            let settings = &model.settings;
            let concerned = if settings.chained {
                settings.chain.contains(&name)
            } else {
                let there = running.is_some_and(|server| server.name == name);
                let done = there && running.map(|server| &server.node) == node.as_ref();
                !done && (there || settings.server.as_ref() == Some(&name))
            };
            (settings.chained, concerned)
        };
        if !concerned || !self.is_connected() {
            return Ok(());
        }
        // Also the automatic choice stays in this location: it is the one that the user has just set up.
        self.raise(false, true, (!chained).then_some(&name)).await
    }

    /// A running tunnel goes over to what is chosen now.
    pub(super) async fn follow(self: &Arc<Self>) -> Outcome {
        if self.is_connected() {
            self.connect().await
        } else {
            Ok(())
        }
    }

    // --- Programs

    /// The programs of the running tunnel, and those that the user has decided something for.
    pub async fn apps(&self) -> Outcome<Value> {
        let on = self.model().phase() == Phase::On;
        let mut list = match on {
            true => ask(Request::Apps, 4).await?,
            false => json!([]),
        };
        let apps = list
            .as_array_mut()
            .ok_or("Служба прислала неверный ответ")?;
        let seen: HashSet<String> = apps
            .iter()
            .filter_map(|app| Some(programs::key(app["id"].as_str()?)))
            .collect();
        for rule in self.settings().apps {
            if !seen.contains(&programs::key(&rule.app)) {
                apps.push(json!({ "id": rule.app, "idle": true }));
            }
        }
        let names = self.programs.clone();
        let mut apps = std::mem::take(apps);
        super::blocking(move || {
            for app in &mut apps {
                let id = app["id"].as_str().unwrap_or_default().to_owned();
                app["name"] = names.name(&id).into();
            }
            Value::from(apps)
        })
        .await
    }

    /// The picture of a program from the list, as a data URL.
    pub async fn app_icon(&self, id: String) -> Outcome<Option<String>> {
        // The page cannot ask for just any file.
        if !self.programs.knows(&id) {
            return Ok(None);
        }
        let icon = super::blocking(move || programs::icon(&id)).await?;
        Ok(icon.map(|(kind, content)| data_url(kind, &content)))
    }

    /// Decides about a program. The running tunnel follows at once.
    pub async fn set_app_rule(&self, rule: AppRule) -> Outcome {
        if !self.programs.knows(&rule.app) {
            return Err("Программа не найдена в списке".into());
        }
        let rules = self.edit(|settings| {
            settings.set_app(rule)?;
            Ok(settings.apps.clone())
        })?;
        if self.model().phase() == Phase::On {
            ask(Request::AppRules { rules }, 5).await?;
        }
        Ok(())
    }

    // --- The system

    pub async fn set_autostart(&self, on: bool) -> Outcome {
        // The folder of a portable app may be gone the next time.
        if self.portable {
            return Err("Автозапуск недоступен в портативной версии".into());
        }
        super::blocking(move || system::set_autostart(on)).await??;
        self.model().autostart = Some(on);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use waevue_core::settings::{Speed, Waves};

    #[test]
    fn changes() {
        let change = |changes: Value| merge(&Settings::default(), changes.as_object().unwrap());
        let new = change(json!({ "mask": 6, "core": "mihomo", "updates": false })).unwrap();
        assert!(new.mask == 6 && new.core == waevue_ipc::Core::Mihomo && !new.updates);
        let new = change(json!({ "waves": "connected", "waves_speed": "fast" })).unwrap();
        assert!(new.waves == Waves::Connected && new.waves_speed == Speed::Fast);
        for bad in [
            json!({ "waves": "sometimes" }),
            json!({ "server": "a" }),
            json!({ "nodes": { "a": "b" } }),
            json!({ "apps": [] }),
            json!({ "mask": "a" }),
            json!({ "core": "sing" }),
            json!({ "dns": "own", "servers": ["127.0.0.1"] }),
        ] {
            assert!(change(bad.clone()).is_err(), "{bad}");
        }
        // Every setting is either open to the page or has a command.
        let all = serde_json::to_value(Settings::default()).unwrap();
        for name in all.as_object().unwrap().keys() {
            let own =
                ["server", "nodes", "chain", "chained", "rules", "apps"].contains(&name.as_str());
            assert!(own != OPEN.contains(&name.as_str()), "{name}");
        }
    }
}
