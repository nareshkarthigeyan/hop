//! reconnect (#124): keeping the phone's networking alive. Android cannot let
//! iroh watch the network (its route monitor and sleep detection are off
//! there), so the app reports network changes, watches [`LinkHealth`] and, if
//! the node stays unreachable with a working network, restarts the network
//! layer in-process: what force-closing the app used to fix.

use std::sync::Mutex;
use std::time::Instant;

use crate::node::{HopNode, lock};
use crate::types::HopError;

/// What the running node reaches right now.
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Record)]
pub struct LinkHealth {
    /// Connected to a home relay: anyone who knows my id can reach me.
    pub relay_connected: bool,
    /// Live sync connections (friends, pubs, anyone).
    pub peers: u32,
    /// Pubs this node uses.
    pub pubs: u32,
    /// At least one of them is connected.
    pub pub_connected: bool,
}

/// One restart at a time (the app may ask from its screen and its service).
static RESTARTING: Mutex<()> = Mutex::new(());

#[uniffi::export]
impl HopNode {
    /// The phone's network changed, or the app came back after a long sleep:
    /// paths are re-checked, dial back-offs earned without a network are
    /// forgotten and pubs redialed at once. Cheap; bursts are debounced.
    pub fn network_changed(&self) {
        if let Some(net) = lock(&self.inner.net).as_ref() {
            net.network_changed();
        }
    }

    /// Relay and peer connections right now; None when networking is stopped.
    pub fn link_health(&self) -> Option<LinkHealth> {
        lock(&self.inner.net).as_ref().map(|n| {
            let h = n.link_health();
            LinkHealth {
                relay_connected: h.relay_connected,
                peers: h.peers,
                pubs: h.pubs,
                pub_connected: h.pub_connected,
            }
        })
    }

    /// Rebuilds the networking layer in-process exactly as a cold start does
    /// (a new endpoint, sockets, relay connection and dialer), keeping the
    /// identity, the store and the listener. Does nothing if networking is
    /// stopped (it was stopped on purpose).
    pub fn restart_network(&self) -> Result<(), HopError> {
        let _one = RESTARTING.lock().unwrap_or_else(|e| e.into_inner());
        if lock(&self.inner.net).is_none() {
            return Ok(());
        }
        let before = self.link_health();
        tracing::warn!(?before, "restarting the network layer");
        let t = Instant::now();
        // The Jam I'm in lives in the network layer: carry it over, or the
        // app keeps a player for a room nothing holds any more.
        let carry = self.with_net(|n| n.jam_detach()).flatten();
        let (cur, announcing) = {
            let jam = lock(&self.inner.jam);
            (jam.current.clone(), jam.announcing.clone())
        };
        let _ = self.stop_net();
        let res = self.start();
        self.jam_after_restart(cur, carry, announcing);
        tracing::info!(
            took_ms = t.elapsed().as_millis() as u64,
            ok = res.is_ok(),
            "network layer restarted"
        );
        res
    }
}
