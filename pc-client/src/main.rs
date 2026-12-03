// SPDX-License-Identifier: GPL-3.0-or-later
//! The PC side of Phone Input.
//!
//! Links the NectarLink core (MPL-2.0) as a library: identity, pairing and
//! the encrypted QUIC link are its; this program only decides what the PC
//! is — a device that takes touchpad and keyboard input from a paired phone
//! and puts it on the local keyboard and mouse — and shows the pairing QR
//! code in the terminal. No GUI, no NectarLink desktop app needed.
//!
//! Pairing *is* consent here: a phone that paired by scanning this QR code
//! is allowed to send input (the core asks per device, off by default).

use std::sync::{Arc, Mutex, OnceLock};

use anyhow::{Context, Result};
use nectarlink_core::{Node, NodeConfig, NodeEvent, PairingEvent, Platform, RemoteInput};
use nectarlink_protocol::DeviceId;
use nectarlink_protocol::messages::{DeviceInfo, DeviceKind};
use inject::Key;

mod inject;
use inject::Injector;

/// What this PC offers the phone (nectarlink-core capability ids).
const CAPABILITIES: &[&str] = &["input.inject", "input.gestures", "clip.write"];

/// The core's per-device switch for remote input (`nectarlink-core/src/remote.rs`).
const REMOTE_INPUT_TOGGLE: &str = "remote_input";

fn main() -> Result<()> {
    tracing_subscriber::fmt()
        .with_env_filter(tracing_subscriber::EnvFilter::try_from_default_env().unwrap_or_else(|_| "info,iroh=warn".into()))
        .with_target(false)
        .init();

    let rt = tokio::runtime::Builder::new_multi_thread().enable_all().build()?;
    rt.block_on(run())
}

async fn run() -> Result<()> {
    let data_dir = dirs::data_local_dir()
        .or_else(|| dirs::home_dir().map(|h| h.join(".local/share")))
        .context("no directory for the identity")?
        .join("phone-input-pc");
    std::fs::create_dir_all(&data_dir)?;

    let mut config = NodeConfig::new(data_dir, own_device_info(), env!("CARGO_PKG_VERSION").to_owned());
    config.capabilities = CAPABILITIES.iter().map(|s| s.to_string()).collect();

    let platform: Arc<InputPlatform> = Arc::new(InputPlatform::new());
    let node = Node::start(config, platform.clone()).await?;
    platform.node.set(node.clone()).ok();
    println!("Phone Input for PC {} — this PC is \"{}\" ({})", env!("CARGO_PKG_VERSION"), node_device_name(), std::env::consts::OS);

    show_pairing_qr(&node).await;

    let mut events = node.events();
    loop {
        let event = tokio::select! {
            event = events.recv() => match event {
                Ok(event) => event,
                Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                Err(_) => break,
            },
            _ = tokio::signal::ctrl_c() => {
                println!("\nShutting down.");
                node.shutdown().await;
                return Ok(());
            }
        };
        match event {
            NodeEvent::Pairing(PairingEvent::Paired(peer)) => {
                println!("Paired with \"{}\" ({}).", peer.info.name, device_label(&peer.id));
                // Pairing is the consent: let this phone send input.
                if let Err(e) = node.set_device_toggle(peer.id, REMOTE_INPUT_TOGGLE, true) {
                    tracing::warn!("couldn't allow remote input for the new phone: {e}");
                }
            }
            NodeEvent::DeviceAdded(peer) => {
                println!("Paired device \"{}\" is known again.", peer.info.name);
                let _ = node.set_device_toggle(peer.id, REMOTE_INPUT_TOGGLE, true);
            }
            NodeEvent::RemoteInputRequested { device } => {
                println!("{} asks to control this PC: allowed (it paired with you).", device_label(&device));
                let _ = node.set_device_toggle(device, REMOTE_INPUT_TOGGLE, true);
            }
            NodeEvent::LinkChanged { device, link } => {
                println!("{} {}", device_label(&device), describe_link(&link));
            }
            _ => {}
        }
    }
    Ok(())
}

/// Prints the pairing link as a QR code (and as text) until a phone has paired.
async fn show_pairing_qr(node: &Node) {
    match node.pairing_start_qr().await {
        Ok(uri) => {
            let link = uri.to_uri();
            println!("\nScan this with Phone Input on the phone (Add a computer › Scan):\n");
            match qrcode::QrCode::new(link.as_bytes()) {
                Ok(code) => {
                    let image = code.render::<qrcode::render::unicode::Dense1x2>().quiet_zone(true).build();
                    println!("{image}");
                }
                Err(e) => tracing::warn!("couldn't render the QR code: {e}"),
            }
            println!("Or paste this link in the phone app:\n  {link}\n");
            println!("Waiting for the phone…  (Ctrl+C quits)\n");
        }
        Err(e) => tracing::error!("pairing couldn't start: {e}"),
    }
}

fn own_device_info() -> DeviceInfo {
    let os = std::env::consts::OS.to_owned();
    let os_ver = os_info();
    DeviceInfo {
        name: node_device_name(),
        kind: if std::env::consts::OS == "macos" && cfg!(target_arch = "aarch64") { DeviceKind::Laptop } else { DeviceKind::Desktop },
        os,
        os_ver,
        model: None,
        accent: None,
        screen: None,
        install_id: None,
    }
}

fn node_device_name() -> String {
    hostname::get().ok().and_then(|h| h.into_string().ok()).unwrap_or_else(|| "PC".to_owned())
}

fn os_info() -> String {
    #[cfg(target_os = "linux")]
    {
        std::fs::read_to_string("/proc/sys/kernel/osrelease").unwrap_or_else(|_| "unknown".to_owned())
    }
    #[cfg(not(target_os = "linux"))]
    {
        std::env::consts::OS.to_owned()
    }
}

fn device_label(id: &DeviceId) -> String {
    id.to_string().chars().take(8).collect::<String>()
}

fn describe_link(link: &nectarlink_core::LinkState) -> String {
    use nectarlink_core::LinkState::*;
    match link {
        Online { rtt_ms, .. } => format!("is online ({rtt_ms} ms)."),
        Connecting => "is connecting…".to_owned(),
        Offline { .. } => "is offline.".to_owned(),
    }
}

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

/// The core's view of this PC: it takes remote input and the phone's clipboard; nothing else.
struct InputPlatform {
    injector: Mutex<Injector>,
    clipboard: Mutex<Option<arboard::Clipboard>>,
    node: OnceLock<Node>,
}

impl InputPlatform {
    fn new() -> Self {
        Self { injector: Mutex::new(Injector::new()), clipboard: Mutex::new(arboard::Clipboard::new().ok()), node: OnceLock::new() }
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
    /// Text by way of the clipboard: the PC's own paste is exact for every character,
    /// whatever the keyboard layout.
    fn paste_text(&self, text: &str) -> Result<(), String> {
        self.set_clipboard(text)?;
        let modifier = if cfg!(target_os = "macos") { Key::Super } else { Key::Ctrl };
        self.injector.lock().unwrap_or_else(|e| e.into_inner()).combo_for_paste(modifier)
    }

    fn dispatch(&self, input: RemoteInput) -> Result<(), String> {
        match input {
            // Outside its keyboard layout a PC types Unicode one key at a time, unreliably
            // (Linux) or not at all; the clipboard is exact everywhere.
            RemoteInput::Text { text } => self.paste_text(&text),
            RemoteInput::Gesture { gesture } => self.injector.lock().unwrap_or_else(|e| e.into_inner()).gesture(gesture),
            other => self.injector.lock().unwrap_or_else(|e| e.into_inner()).apply(other),
        }
    }
}

