//! chat lane (#121): view-once photos and videos.
//!
//! The attachment is sealed under a fresh random key ([`chat::seal_media`]); the ciphertext is a
//! blob served by hash like any chat attachment, so pubs and relays only ever hold ciphertext.
//! The key travels only inside the end-to-end sealed card record (kind 34), and every store
//! keeps that record with the key zeroed: the app receives the key once, in the `ChatApp`
//! event, and keeps it wrapped by the phone's keystore. Opening deletes the ciphertext before
//! the plaintext is handed back, so it can never be decrypted on this phone again. The sender
//! keeps only the ciphertext (to serve it) until it's opened or 14 days pass.

use hop_proto::chat::{self, APP_VIEW_ONCE, VIEW_ONCE_HEAD};
use zeroize::Zeroizing;

use crate::chat::{ChatItemView, parse_chat};
use crate::node::HopNode;
use crate::types::HopError;
use crate::views::hex;

fn parse_hash(s: &str) -> Result<[u8; 32], HopError> {
    hop_store::blobs::from_hex(s).ok_or_else(|| HopError::invalid("bad hash"))
}

/// The record data: key ‖ hash ‖ size ‖ details.
pub(crate) fn view_once_data(
    key: &[u8; 32],
    hash: &[u8; 32],
    size: u32,
    details: &[u8],
) -> Zeroizing<Vec<u8>> {
    let mut d = Zeroizing::new(Vec::with_capacity(VIEW_ONCE_HEAD + details.len()));
    d.extend_from_slice(key);
    d.extend_from_slice(hash);
    d.extend_from_slice(&size.to_le_bytes());
    d.extend_from_slice(details);
    d
}

#[uniffi::export]
impl HopNode {
    /// chat lane (#121): sends a view-once photo or video. `media` is the plaintext (it is sealed
    /// here and only the ciphertext is kept); `details` is the app's JSON (kind, size, mime;
    /// never a preview). `text` is the line older apps show. Returns the card.
    pub fn chat_view_once_send(
        &self,
        chat: String,
        text: String,
        media: Vec<u8>,
        details: Vec<u8>,
    ) -> Result<ChatItemView, HopError> {
        parse_chat(&chat)?;
        let media = Zeroizing::new(media);
        let sealed = chat::seal_media(&media).map_err(|e| HopError::invalid(e.to_string()))?;
        let key = Zeroizing::new(sealed.key);
        self.blobs()
            .put_own(&sealed.ciphertext)
            .map_err(|e| HopError::Storage { msg: e.to_string() })?;
        let data = view_once_data(&key, &sealed.hash, sealed.ciphertext.len() as u32, &details);
        self.chat_card_send(chat, APP_VIEW_ONCE, text, data.to_vec())
    }

    /// chat lane (#121): the view-once ciphertext is on this phone.
    pub fn view_once_held(&self, hash: String) -> bool {
        parse_hash(&hash)
            .map(|h| self.blobs().has(&h))
            .unwrap_or(false)
    }

    /// chat lane (#121): asks the sender (`author`) for a view-once attachment again.
    pub fn view_once_fetch(&self, hash: String, size: u32, author: String) -> Result<(), HopError> {
        let h = parse_hash(&hash)?;
        if self.blobs().has(&h) {
            self.emit(vec![crate::types::HopEvent::ImageReady { hash: hex(&h) }]);
            return Ok(());
        }
        let a = hop_proto::keys::PublicKey::parse(author.trim())
            .map_err(|_| HopError::invalid("bad feed"))?;
        self.with_net(|net| net.fetch_blob(h, size, vec![a]))
            .ok_or_else(|| HopError::Network {
                msg: "not started".into(),
            })
    }

    /// chat lane (#121): opens a view-once attachment once. The ciphertext is read, deleted from
    /// disk, then decrypted in memory; the plaintext is only ever returned, never stored. `None`
    /// if it isn't here (already opened, or not downloaded) or the key doesn't match.
    pub fn view_once_open(&self, hash: String, key: Vec<u8>) -> Option<Vec<u8>> {
        let h = parse_hash(&hash).ok()?;
        let key = Zeroizing::new(key);
        let k: [u8; 32] = key.as_slice().try_into().ok()?;
        let k = Zeroizing::new(k);
        let ct = {
            let mut blobs = self.blobs();
            let ct = blobs.get(&h);
            blobs.remove(&h);
            ct?
        };
        chat::open_media(&ct, &k, &h)
    }

    /// chat lane (#121): drops a view-once attachment's ciphertext (the sender, once it was
    /// opened or after 14 days; the recipient, when the card goes away).
    pub fn view_once_forget(&self, hash: String) -> bool {
        parse_hash(&hash)
            .map(|h| self.blobs().remove(&h))
            .unwrap_or(false)
    }
}
