# Security notes

## View-once photos (#121)

A view-once photo can be opened once by each person it was sent to, then it is gone from their
phone. The sender can't view it again either.

### How it works

1. **Sealing.** The sender's core encrypts the photo under a fresh random 256-bit key
   (ChaCha20-Poly1305, the chat attachment cipher). The ciphertext becomes a blob addressed by its
   hash. The key is never in the blob.
2. **The key travels sealed.** The key, hash and size go in a card record (chat app kind 34)
   inside the chat message. That message is sealed end to end to its recipients, the same way as
   every private or group message.
3. **No key at rest in the database.** Every phone stores the kind-34 record with the key bytes
   zeroed (`AppRecord::strip_secret`). The app sees the key once, in the `ChatApp` event as the
   message arrives.
4. **Wrapped on arrival.** The app immediately wraps the key with a fresh per-item AES-256-GCM key
   in the Android Keystore:
   - The keystore key is non-exportable, and StrongBox-backed when the phone has StrongBox.
   - Only the wrapped key is written, to `noBackupFilesDir/viewonce/<hash>.k`. The plaintext key
     is zeroed.
5. **Opening, in this order:**
   - The app makes sure the ciphertext is on the phone; if not, it fetches it and leaves the key
     alone.
   - It reads the wrapped key and unwraps it in memory.
   - It writes the "opened" marker (fsync), overwrites and deletes `<hash>.k`, and deletes the
     keystore entry. A crash from here on still counts as opened.
   - The core reads the ciphertext and deletes the blob file, then decrypts in memory.
   - The viewer decodes the bytes with `BitmapFactory.decodeByteArray`. No image loader is used, so
     there is no memory or disk cache, no thumbnail and no MediaStore entry. The bytes are then
     zeroed.
   - When the viewer closes or goes to the background, the bitmap is erased and recycled.
6. **Receipts and expiry.**
   - Opening sends an "opened" record (kind 45).
   - In a private chat, the sender's core deletes its ciphertext on that receipt. In a group, it
     does so once every member has opened it.
   - In any case, the sender deletes its ciphertext 14 days after sending.
   - The sender never stores the key: its own copy of the record is stored zeroed like everyone
     else's.
7. **The viewer window.**
   - `FLAG_SECURE` blocks screenshots and screen recording, and blanks the Recents thumbnail;
     `setRecentsScreenshotEnabled(false)` also applies on Android 13+.
   - Mirrored or cast screens show black. The viewer also refuses to open while a presentation
     display is connected.
   - On Android 14+, a screen-capture attempt sends a kind-46 record, and the sender sees "tried
     to capture the screen".
   - The activity is excluded from Recents and history. There is no save, share, forward, quote,
     copy or "draw on it".
8. **Left out of everything else:** forwarding, chat search, the chat info Media and Links tabs,
   and backups. A reply to one quotes only the words "View-once photo" (or video), never the
   media or its key. The app has `allowBackup=false`, data extraction rules that exclude
   everything, and the wrapped keys sit in `noBackupFilesDir`.
9. **Older apps** see only the line "📷 Photo · view once / Update Hop to open it". They never get
   the media: they skip the unknown record, so they never learn the key or the hash.

### What it protects against

- **Later recovery from the recipient's phone,** including a full disk image taken after viewing.
  The ciphertext file is deleted and the per-item keystore key is destroyed. The wrapped key was
  only ever decryptable inside the keystore, so the photo can't be decrypted from what remains.
- **Pubs and relays.** They only ever handle sealed messages and, at most, ciphertext blobs.
  Without the key, which only travels inside the end-to-end sealed message, a blob is opaque.
  Pubs don't fetch chat attachments: they can't read the sealed message that names them.
- **A second viewing** on the recipient's phone, including after a crash mid-view.
- **The sender re-viewing it** in the app.

### What it does not protect against

- **A camera, or another phone, pointed at the screen.** Nothing can stop this. The app doesn't
  claim otherwise in its interface, and this document is the place where it's stated.
- **A rooted phone, or malware with live access while the photo is open.** It can read process
  memory or hook the decoder.
- **Captures the OS doesn't report,** such as capture tools that ignore `FLAG_SECURE`, or a
  modified OS.
- **Recovery of the key from the signed feed log.** Messages are sealed to their recipients and to
  the sender, and feed logs are append-only. So someone holding a recipient's (or the sender's)
  identity key could later re-derive the item key from the stored message. That only matters while
  some copy of the ciphertext still exists:
  - the sender's copy, until it's opened or for at most 14 days;
  - a copy a peer happened to fetch.

  After that, the key decrypts nothing.
- **Delivery timing.** A recipient who never opens it leaves the sender's ciphertext on the
  sender's phone for up to 14 days.

### Not done yet

- **View-once videos.** Chat attachments are capped at 200 KB per blob, which is too small for
  video. The card format already has a type field (`"t":"video"`), so videos can follow once
  attachments can span several blobs.
- **A pub-side expiry or deletion request.** This is a network-protocol change, outside the chat
  lane. Today pubs never fetch chat attachments, so there's nothing for them to delete.
