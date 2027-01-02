//! The traffic of the last weeks by days, for the profile page.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// As many days as the phones keep: 18 weeks.
pub const DAYS: i32 = 18 * 7;

#[derive(Debug, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct History {
    /// Bytes by the number of the day since 1970.
    days: BTreeMap<i32, u64>,
    /// What the last tunnel had carried when it was counted, and for how many seconds it had run. A tunnel
    /// goes on while the app is restarted: its traffic is not counted twice.
    uptime: u64,
    total: u64,
}

impl History {
    /// Counts what the tunnel has carried since the last time. Returns whether there was anything.
    pub fn count(&mut self, day: i32, uptime: u64, total: u64) -> bool {
        // Also what the service says when the core did not answer.
        if total == 0 {
            return false;
        }
        let same = uptime >= self.uptime && total >= self.total;
        let new = total - if same { self.total } else { 0 };
        (self.uptime, self.total) = (uptime, total);
        if new == 0 {
            return false;
        }
        *self.days.entry(day).or_default() += new;
        self.days.retain(|&other, _| other > day - DAYS);
        true
    }

    /// The bytes of each day, today is the last one.
    pub fn days(&self, today: i32) -> Vec<u64> {
        (today - DAYS + 1..=today)
            .map(|day| self.days.get(&day).copied().unwrap_or_default())
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn traffic_is_counted_once() {
        let mut history = History::default();
        assert!(!history.count(100, 1, 0));
        assert!(history.count(100, 2, 50) && history.count(100, 5, 80));
        assert!(!history.count(100, 6, 80));
        // The core did not answer for a moment.
        assert!(!history.count(100, 7, 0) && history.count(100, 8, 90));
        // The app was restarted, the tunnel was not.
        let text = serde_json::to_vec(&history).unwrap();
        let mut history: History = serde_json::from_slice(&text).unwrap();
        assert!(history.count(101, 9, 100));
        // Another tunnel begins from zero.
        assert!(history.count(101, 1, 7));
        let days = history.days(101);
        assert_eq!(days.len(), 126);
        assert_eq!(days[123..], [0, 90, 17]);
        assert!(history.count(100 + DAYS, 5, 9));
        assert_eq!(history.days(100 + DAYS)[..2], [17, 0]);
    }
}
