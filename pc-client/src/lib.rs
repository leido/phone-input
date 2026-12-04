// SPDX-License-Identifier: GPL-3.0-or-later
//! The PC side of Phone Input, as a library: the NectarLink core (MPL-2.0)
//! does identity, pairing and the encrypted QUIC link; this decides what the
//! PC is — a device that takes touchpad and keyboard input from a paired
//! phone and puts it on the local keyboard and mouse — and reports what
//! happens (phones pairing, connecting) to whoever shows it: the terminal
//! (`phone-input-pc`) or the desktop app (`phone-input-pc-gui`).
//!
//! Pairing *is* consent here: a phone that paired by scanning this PC's QR
//! code is allowed to send input (the core asks per device, off by default).

use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use anyhow::{Context, Result};
use nectarlink_core::{Node, NodeConfig, NodeEvent, PairingEvent, Platform, RemoteInput};
use nectarlink_protocol::DeviceId;
use nectarlink_protocol::messages::{DeviceInfo, DeviceKind};

pub mod inject;
#[cfg(target_os = "linux")]
pub mod virtual_keyboard;
pub mod wayland;
use inject::{Injector, Key};

/// What this PC offers the phone (nectarlink-core capability ids).
const CAPABILITIES: &[&str] = &["input.inject", "input.gestures", "clip.write"];

/// The phone's own capability id, this project's addition: this PC types text as a
/// keyboard, character by character as the phone sends it, so the phone needn't
/// buffer a text and paste it (see `wayland.rs` for where Linux gets it from).
const TEXT_LIVE: &str = "input.text_live";

/// How this PC types text, for the log and the UIs.
#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "snake_case")]
pub enum TextInput {
    /// Windows, macOS: the platform's API takes the characters themselves.
    PlatformApi,
    #[cfg(target_os = "linux")]
    WaylandVirtualKeyboard,
    #[cfg(target_os = "linux")]
    WaylandLibei,
    /// Only the keys of the PC's layout: text goes by the clipboard and is pasted.
    ClipboardOnly,
}

impl std::fmt::Display for TextInput {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let text = match self {
            TextInput::PlatformApi => "the platform's keyboard API (any character)",
            #[cfg(target_os = "linux")]
            TextInput::WaylandVirtualKeyboard => "pasted (the virtual keyboard is tried only with PHONEINPUT_TYPE_KEYS=1)",
            #[cfg(target_os = "linux")]
            TextInput::WaylandLibei => "libei through the desktop portal (the PC's layout; other text is pasted)",
            TextInput::ClipboardOnly => "clipboard and paste only",
        };
        f.write_str(text)
    }
}

/// What this PC can use to type text, found before the node starts.
pub async fn text_input() -> TextInput {
    if !cfg!(target_os = "linux") {
        return TextInput::PlatformApi;
    }
    #[cfg(target_os = "linux")]
    {
        use wayland::{TextEngine, Wayland};
        match Wayland::typing_possible().await {
            Some(TextEngine::VirtualKeyboard) => TextInput::WaylandVirtualKeyboard,
            Some(TextEngine::Libei) => TextInput::WaylandLibei,
            None => TextInput::ClipboardOnly,
        }
    }
    #[cfg(not(target_os = "linux"))]
    {
        TextInput::ClipboardOnly
    }
}

/// The core's per-device switch for remote input (`nectarlink-core/src/remote.rs`).
const REMOTE_INPUT_TOGGLE: &str = "remote_input";

/// What the UIs show about a phone.
#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize)]
pub struct Phone {
    pub id: String,
    pub name: String,
    pub online: bool,
    pub rtt_ms: Option<u32>,
}

/// A line for the log pane / the terminal.
#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize)]
pub struct Notice {
    pub time: String,
    pub text: String,
}

/// A running receiver: the node, the phones as last seen, the pairing link,
/// and the last notices for whoever shows them late.
pub struct Receiver {
    node: Node,
    /// Kept alive with the receiver (the node holds it too; this makes the ownership explicit).
    #[allow(dead_code)]
    platform: Arc<InputPlatform>,
    pairing: Mutex<Option<String>>,
    devices: Mutex<Vec<Phone>>,
    notices: Mutex<Vec<Notice>>,
    text_input: TextInput,
}

const NOTICES_KEPT: usize = 50;

impl Receiver {
    /// Starts the node (identity in [data_dir]) and begins QR pairing.
    pub async fn start(data_dir: std::path::PathBuf) -> Result<Arc<Self>> {
        std::fs::create_dir_all(&data_dir)?;
        let mut config = NodeConfig::new(data_dir, own_device_info(), env!("CARGO_PKG_VERSION").to_owned());
        let text = text_input().await;
        tracing::info!("text input: {text}");
        config.capabilities = CAPABILITIES.iter().map(|s| s.to_string()).collect();
        if text != TextInput::ClipboardOnly {
            config.capabilities.push(TEXT_LIVE.to_owned());
        }
        let platform: Arc<InputPlatform> = Arc::new(InputPlatform::new());
        platform.me.set(Arc::downgrade(&platform)).ok();
        let node = Node::start(config, platform.clone()).await?;
        platform.node.set(node.clone()).ok();
        let pairing = node.pairing_start_qr().await?.to_uri();
        use nectarlink_core::LinkState::*;
        // The phones paired before: known from the start, with whatever link they have now.
        let devices: Vec<Phone> = node.paired_devices().unwrap_or_default().into_iter().map(|p| Phone {
            id: p.id.to_string(),
            name: p.info.name,
            online: matches!(p.link, Online { .. }),
            rtt_ms: match p.link {
                Online { rtt_ms, .. } => Some(rtt_ms),
                _ => None,
            },
        }).collect();
        Ok(Arc::new(Self {
            node,
            platform,
            pairing: Mutex::new(Some(pairing)),
            devices: Mutex::new(devices),
            notices: Mutex::new(Vec::new()),
            text_input: text,
        }))
    }

    /// How this PC types text (see [TextInput]).
    pub fn text_input(&self) -> TextInput {
        self.text_input
    }

    /// Starts with the identity under the platform's local-data directory.
    pub async fn start_default() -> Result<Arc<Self>> {
        let dir = dirs::data_local_dir()
            .or_else(|| dirs::home_dir().map(|h| h.join(".local/share")))
            .context("no directory for the identity")?
            .join("phone-input-pc");
        Self::start(dir).await
    }

    pub fn node(&self) -> &Node {
        &self.node
    }

    pub fn device_name(&self) -> String {
        node_device_name()
    }

    /// The `nectarlink://pair` link the phone scans, as long as pairing is open.
    pub fn pairing_link(&self) -> Option<String> {
        self.pairing.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    /// Opens QR pairing again (it times out in the core after a few minutes).
    pub async fn pair_again(&self) -> Result<String> {
        let link = self.node.pairing_start_qr().await?.to_uri();
        *self.pairing.lock().unwrap_or_else(|e| e.into_inner()) = Some(link.clone());
        Ok(link)
    }

    pub fn phones(&self) -> Vec<Phone> {
        self.devices.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    /// Records a notice the app itself has to show (not from the node).
    pub fn note_public(&self, notice: Notice) -> Notice {
        self.note(notice)
    }

    /// The last notices, oldest first (what a window that opened late missed).
    pub fn notices(&self) -> Vec<Notice> {
        self.notices.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    fn note(&self, notice: Notice) -> Notice {
        let mut list = self.notices.lock().unwrap_or_else(|e| e.into_inner());
        list.push(notice.clone());
        if list.len() > NOTICES_KEPT {
            let excess = list.len() - NOTICES_KEPT;
            list.drain(0..excess);
        }
        notice
    }

    /// Takes one event from the node and folds it into what the UIs show:
    /// returns the notice to print, if any.
    pub fn handle(&self, event: NodeEvent) -> Option<Notice> {
        match event {
            NodeEvent::Pairing(PairingEvent::Paired(peer)) => {
                let note = format!("Paired with \"{}\".", peer.info.name);
                // Pairing is the consent: let this phone send input.
                if let Err(e) = self.node.set_device_toggle(peer.id, REMOTE_INPUT_TOGGLE, true) {
                    tracing::warn!("couldn't allow remote input for the new phone: {e}");
                }
                self.remember(peer.id, peer.info.name);
                Some(self.note(Notice::now(note)))
            }
            NodeEvent::DeviceAdded(peer) => {
                let _ = self.node.set_device_toggle(peer.id, REMOTE_INPUT_TOGGLE, true);
                self.remember(peer.id, peer.info.name);
                None
            }
            NodeEvent::RemoteInputRequested { device } => {
                let _ = self.node.set_device_toggle(device, REMOTE_INPUT_TOGGLE, true);
                Some(self.note(Notice::now(format!("{} asked to control this PC: allowed (it paired with you).", label(&device)))))
            }
            NodeEvent::PeerInfoChanged { device, info, .. } => {
                self.remember(device, info.name);
                None
            }
            NodeEvent::LinkChanged { device, link } => {
                use nectarlink_core::LinkState::*;
                let (online, rtt) = match link {
                    Online { rtt_ms, .. } => (true, Some(rtt_ms)),
                    _ => (false, None),
                };
                self.update(device, |p| {
                    p.online = online;
                    p.rtt_ms = rtt;
                });
                let name = self.devices.lock().unwrap_or_else(|e| e.into_inner()).iter().find(|p| p.id == device.to_string()).map(|p| p.name.clone()).unwrap_or_else(|| label(&device));
                Some(self.note(Notice::now(match link {
                    Online { rtt_ms, .. } => format!("{name} is online ({rtt_ms} ms)."),
                    Connecting => format!("{name} is connecting…"),
                    Offline { .. } => format!("{name} is offline."),
                })))
            }
            _ => None,
        }
    }

    fn remember(&self, id: DeviceId, name: String) {
        let id = id.to_string();
        let mut devices = self.devices.lock().unwrap_or_else(|e| e.into_inner());
        match devices.iter_mut().find(|p| p.id == id) {
            Some(p) => p.name = name,
            None => devices.push(Phone { id, name, online: false, rtt_ms: None }),
        }
    }

    fn update(&self, id: DeviceId, change: impl FnOnce(&mut Phone)) {
        let id = id.to_string();
        let mut devices = self.devices.lock().unwrap_or_else(|e| e.into_inner());
        match devices.iter_mut().find(|p| p.id == id) {
            Some(p) => change(p),
            None => {
                let mut p = Phone { id, name: String::new(), online: false, rtt_ms: None };
                change(&mut p);
                if p.name.is_empty() {
                    p.name = p.id.chars().take(8).collect();
                }
                devices.push(p);
            }
        }
    }

    /// Shuts the node down.
    pub async fn shutdown(&self) {
        self.node.shutdown().await;
    }
}

impl Notice {
    pub fn now(text: impl Into<String>) -> Self {
        let time = chrono::Local::now().format("%H:%M:%S").to_string();
        Self { time, text: text.into() }
    }
}

fn label(id: &DeviceId) -> String {
    id.to_string().chars().take(8).collect()
}

fn own_device_info() -> DeviceInfo {
    DeviceInfo {
        name: node_device_name(),
        kind: if std::env::consts::OS == "macos" && cfg!(target_arch = "aarch64") { DeviceKind::Laptop } else { DeviceKind::Desktop },
        os: std::env::consts::OS.to_owned(),
        os_ver: os_version(),
        model: None,
        accent: None,
        screen: None,
        install_id: None,
    }
}

fn node_device_name() -> String {
    hostname::get().ok().and_then(|h| h.into_string().ok()).unwrap_or_else(|| "PC".to_owned())
}

fn os_version() -> String {
    #[cfg(target_os = "linux")]
    {
        std::fs::read_to_string("/proc/sys/kernel/osrelease").unwrap_or_else(|_| "unknown".to_owned())
    }
    #[cfg(not(target_os = "linux"))]
    {
        std::env::consts::OS.to_owned()
    }
}

/// The core's view of this PC: it takes remote input and the phone's clipboard; nothing else.
pub struct InputPlatform {
    injector: Mutex<Injector>,
    clipboard: Mutex<Option<arboard::Clipboard>>,
    node: OnceLock<Node>,
    /// Text this PC can't type as a keyboard, waiting to be pasted together with what
    /// follows while the phone keeps typing (see [InputPlatform::paste_later]).
    pending_paste: Mutex<Option<PendingPaste>>,
    /// This platform as the node holds it, for the paste timer to find it (`Arc` isn't `&self`).
    me: OnceLock<std::sync::Weak<InputPlatform>>,
    /// The run of pastes under way (see [PasteRun]).
    paste_run: Mutex<PasteRun>,
}

/// How long after the first untypeable piece its paste happens, unless more input arrives
/// first: long enough for an IME's word to arrive whole, short enough to feel typed.
const PASTE_DELAY: std::time::Duration = std::time::Duration::from_millis(150);

struct PendingPaste {
    text: String,
    flush: tokio::task::JoinHandle<()>,
}

impl InputPlatform {
    fn new() -> Self {
        Self {
            injector: Mutex::new(Injector::new()),
            clipboard: Mutex::new(arboard::Clipboard::new().ok()),
            node: OnceLock::new(),
            pending_paste: Mutex::new(None),
            me: OnceLock::new(),
            paste_run: Mutex::new(PasteRun::default()),
        }
    }
}

impl Platform for InputPlatform {
    fn remote_input(&self, _peer: &DeviceId, input: RemoteInput) -> Result<(), String> {
        // `RemoteInput`'s Debug never prints typed text (protocol §11).
        tracing::debug!("input {input:?}");
        let r = self.dispatch(input);
        if let Err(e) = &r {
            tracing::warn!("injecting input failed: {e}");
        }
        r
    }

    fn set_clipboard(&self, text: &str) -> Result<(), String> {
        let mut guard = self.clipboard.lock().unwrap_or_else(|e| e.into_inner());
        let via_arboard = (|| -> Result<(), String> {
            if guard.is_none() {
                *guard = Some(arboard::Clipboard::new().map_err(|e| e.to_string())?);
            }
            guard.as_mut().expect("just set").set_text(text.to_owned()).map_err(|e| e.to_string())
        })();
        match via_arboard {
            Ok(()) => Ok(()),
            Err(e) => write_clipboard_by_tool(text).map_err(|t| format!("{e}; and {t}")),
        }
    }
}

impl InputPlatform {
    fn dispatch(&self, input: RemoteInput) -> Result<(), String> {
        match input {
            // Typed where a path reaches every character (Linux: `wayland.rs`; elsewhere:
            // the platform's API). Otherwise by the clipboard, which is exact everywhere —
            // and, as the phone types along, pasted once per pause rather than once per piece.
            RemoteInput::Text { text } => {
                // Linux: pasted, like text the keyboard paths can't type. Keystroke injection
                // through the compositor's virtual keyboard looked right in the protocol trace
                // but Chromium-based apps lost characters of it, whatever the pacing, so it is
                // not the default; `PHONEINPUT_TYPE_KEYS=1` tries it.
                let typed = if cfg!(target_os = "linux") && !std::env::var_os("PHONEINPUT_TYPE_KEYS").is_some() {
                    Ok(false)
                } else {
                    self.injector.lock().unwrap_or_else(|e| e.into_inner()).type_text(&text)
                };
                // Never the text itself (protocol §11): how much, to see it arrive.
                tracing::debug!("typing {} character(s)", text.chars().count());
                match typed {
                Ok(true) => {
                    self.flush_paste()?;
                    Ok(())
                }
                Ok(false) => self.paste_later(&text),
                Err(e) if cfg!(target_os = "linux") => {
                    tracing::warn!("typing as a keyboard failed ({e}); pasting instead");
                    self.paste_later(&text)
                }
                Err(e) => Err(e),
                }
            },
            // Anything else comes after the text before it.
            RemoteInput::Gesture { gesture } => {
                self.flush_paste()?;
                self.injector.lock().unwrap_or_else(|e| e.into_inner()).gesture(gesture)
            }
            other => {
                self.flush_paste()?;
                self.injector.lock().unwrap_or_else(|e| e.into_inner()).apply(other)
            }
        }
    }

    /// Text for the clipboard, pasted in [PASTE_DELAY] unless more text follows, which
    /// joins it; the next key, button or pointer input pastes it first.
    fn paste_later(&self, text: &str) -> Result<(), String> {
        let mut pending = self.pending_paste.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(waiting) = &mut *pending {
            waiting.text.push_str(text);
            return Ok(());
        }
        let spawn = tokio::runtime::Handle::try_current();
        let Err(_) = spawn else {
            // Not on the node's runtime (a test): nothing to wait for.
            return self.paste_text(text);
        };
        let Some(me) = self.me.get().cloned() else {
            return self.paste_text(text);
        };
        let flush = spawn.unwrap().spawn(async move {
            tokio::time::sleep(PASTE_DELAY).await;
            if let Some(me) = me.upgrade() {
                if let Err(e) = me.flush_paste() {
                    tracing::warn!("pasting text failed: {e}");
                }
            }
        });
        *pending = Some(PendingPaste { text: text.to_owned(), flush });
        Ok(())
    }

    /// Pastes the text waiting, if any.
    pub fn flush_paste(&self) -> Result<(), String> {
        let Some(waiting) = self.pending_paste.lock().unwrap_or_else(|e| e.into_inner()).take() else {
            return Ok(());
        };
        waiting.flush.abort();
        if waiting.text.is_empty() {
            return Ok(());
        }
        self.paste_text(&waiting.text)
    }

    /// Text by way of the clipboard: the PC's own paste is exact for every character,
    /// whatever the keyboard layout. What the clipboard held before the phone started
    /// pasting is put back [CLIPBOARD_RESTORE_DELAY] after the last paste of a run, so
    /// copying on the PC survives the phone's typing.
    fn paste_text(&self, text: &str) -> Result<(), String> {
        let (generation, saved) = {
            let mut run = self.paste_run.lock().unwrap_or_else(|e| e.into_inner());
            run.generation += 1;
            if run.saved.is_none() {
                run.saved = self.clipboard_text();
            }
            (run.generation, run.saved.clone())
        };
        self.set_clipboard(text)?;
        let modifier = if cfg!(target_os = "macos") { Key::Super } else { Key::Ctrl };
        self.injector.lock().unwrap_or_else(|e| e.into_inner()).combo_for_paste(modifier)?;
        if let (Some(saved), Some(me)) = (saved, self.me.get().cloned()) {
            let pasted = text.to_owned();
            if let Ok(runtime) = tokio::runtime::Handle::try_current() {
                runtime.spawn(async move {
                    tokio::time::sleep(CLIPBOARD_RESTORE_DELAY).await;
                    if let Some(me) = me.upgrade() {
                        let _ = tokio::task::spawn_blocking(move || me.restore_clipboard(&saved, &pasted, generation)).await;
                    }
                });
            }
        }
        Ok(())
    }

    /// What the clipboard holds, if it is text and the clipboard can be read.
    fn clipboard_text(&self) -> Option<String> {
        let mut guard = self.clipboard.lock().unwrap_or_else(|e| e.into_inner());
        if guard.is_none() {
            *guard = Some(arboard::Clipboard::new().ok()?);
        }
        guard.as_mut()?.get_text().ok().filter(|t| !t.is_empty())
    }

    /// Puts [saved] back once the run of pastes that ended with [generation] is over, unless
    /// the clipboard has moved on since (the user copied something, or a later paste came).
    fn restore_clipboard(&self, saved: &str, pasted: &str, generation: u64) -> Result<(), String> {
        {
            let mut run = self.paste_run.lock().unwrap_or_else(|e| e.into_inner());
            if run.generation != generation {
                return Ok(());
            }
            run.saved = None;
        }
        let mut guard = self.clipboard.lock().unwrap_or_else(|e| e.into_inner());
        let clipboard = guard.as_mut().ok_or("no clipboard")?;
        if clipboard.get_text().ok().as_deref() != Some(pasted) {
            return Ok(());
        }
        clipboard.set_text(saved.to_owned()).map_err(|e| e.to_string())
    }
}

/// A run of pastes: what the clipboard held before it, and which paste was last.
#[derive(Default)]
struct PasteRun {
    generation: u64,
    saved: Option<String>,
}

/// How long after a paste the clipboard gets its previous content back: the focused
/// application reads the clipboard when it handles the paste, which is not instant.
const CLIPBOARD_RESTORE_DELAY: Duration = Duration::from_millis(800);

/// When the clipboard library can't reach the display (a session it wasn't started in, mostly),
/// the usual clipboard tools still can: the text goes in over stdin, never on a command line.
fn write_clipboard_by_tool(text: &str) -> Result<(), String> {
    use std::io::Write;
    let mut last = "no clipboard tool".to_owned();
    for (program, args) in [("wl-copy", &[][..]), ("xclip", &["-selection", "clipboard"][..]), ("xsel", &["--clipboard", "--input"][..])] {
        match std::process::Command::new(program).args(args).stdin(std::process::Stdio::piped()).spawn() {
            Ok(mut child) => {
                if let Some(stdin) = child.stdin.as_mut() {
                    if let Err(e) = stdin.write_all(text.as_bytes()) {
                        last = format!("{program}: {e}");
                        continue;
                    }
                }
                drop(child.stdin.take());
                match child.wait() {
                    Ok(status) if status.success() => return Ok(()),
                    Ok(status) => last = format!("{program} exited with {status}"),
                    Err(e) => last = format!("{program}: {e}"),
                }
            }
            Err(e) => last = format!("{program}: {e}"),
        }
    }
    Err(last)
}

/// Renders a pairing link as an SVG QR code (the GUI shows it; the terminal prints blocks).
pub fn qr_svg(link: &str) -> Result<String> {
    let code = qrcode::QrCode::new(link.as_bytes()).map_err(|e| anyhow::anyhow!("{e}"))?;
    Ok(code.render::<qrcode::render::svg::Color>().min_dimensions(280, 280).quiet_zone(true).build())
}

/// Prints the pairing link as a QR code into the terminal, plus the link itself.
pub fn print_qr(link: &str) {
    println!("Scan this with Phone Input on the phone (Add a computer › Scan):\n");
    match qrcode::QrCode::new(link.as_bytes()) {
        Ok(code) => {
            let image = code.render::<qrcode::render::unicode::Dense1x2>().quiet_zone(true).build();
            println!("{image}");
        }
        Err(e) => tracing::warn!("couldn't render the QR code: {e}"),
    }
    println!("Or paste this link in the phone app:\n  {link}\n");
}

/// Waits for the next node event, or for [every] to elapse, so callers can also do periodic work.
pub async fn next_event(events: &mut tokio::sync::broadcast::Receiver<NodeEvent>, every: Duration) -> Option<NodeEvent> {
    match tokio::time::timeout(every, events.recv()).await {
        Ok(Ok(event)) => Some(event),
        Ok(Err(tokio::sync::broadcast::error::RecvError::Lagged(_))) => None,
        Ok(Err(_)) => None,
        Err(_) => None,
    }
}
