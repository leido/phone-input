// SPDX-License-Identifier: GPL-3.0-or-later
//! Linux, Wayland sessions: the compositor's own input paths.
//!
//! `/dev/uinput` (see `inject.rs`) is a keyboard with the PC's layout: it can press
//! the keys that exist, not type "你好" or "é". Wayland has two ways to type any
//! character as a keyboard would, each its own protocol, and which one a compositor
//! offers is a property of the compositor — so that is what is probed, not the
//! desktop's name:
//!
//! | Compositors | Protocol | What it gives |
//! | --- | --- | --- |
//! | Sway, Hyprland, niri, river, Wayfire, labwc (wlroots) | `zwp_virtual_keyboard_v1`, `zwlr_virtual_pointer_v1` | ASCII and the commonest Chinese characters, typed as keys; other text pasted; pointer too; no permission prompt |
//! | GNOME 46+, KDE Plasma 6, COSMIC | libei through the XDG RemoteDesktop portal | the keys of the PC's own layout (ASCII, in practice) and the pointer; one consent dialog, remembered |
//! | GNOME before 46, KDE Plasma 5, X11 | — | uinput only; text by paste |
//!
//! Both protocols are spoken by `wdotool-core`, the engine behind `wdotool`. Where
//! libei is the only path, text with characters outside the PC's layout still goes by
//! the clipboard: [Wayland::type_text] says so by returning `false`.

#![cfg(target_os = "linux")]

use std::future::Future;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use crate::virtual_keyboard::VirtualKeyboard;
use wdotool_core::backend::detector::{self, BackendKind, Environment};
use wdotool_core::{Backend, KeyDirection, MouseButton};

/// How text is typed.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TextEngine {
    /// `zwp_virtual_keyboard_v1` with this app's own, fixed keymap (`virtual_keyboard.rs`):
    /// ASCII and the commonest Chinese characters are keys; other text is pasted.
    VirtualKeyboard,
    /// libei: the compositor's own keymap decides what can be typed.
    Libei,
}

impl TextEngine {
    pub fn name(self) -> &'static str {
        match self {
            TextEngine::VirtualKeyboard => "Wayland virtual keyboard",
            TextEngine::Libei => "libei (desktop portal)",
        }
    }
}

type Ready = (TextEngine, Arc<dyn Backend>);

/// Brings up one of the protocols, as `wdotool --backend <name>` would.
async fn build(kind: BackendKind) -> wdotool_core::Result<Arc<dyn Backend>> {
    detector::build(&Environment::detect(), Some(kind)).await.map(Arc::from)
}

/// The wlroots backend, but only if the compositor gave it a virtual pointer: the
/// connection itself also succeeds on compositors without the protocols (KDE, GNOME),
/// which report no pointer then.
async fn virtual_pointer() -> Option<Arc<dyn Backend>> {
    let backend = build(BackendKind::WlrProtocols).await.ok()?;
    backend.capabilities().pointer_move_relative.then_some(backend)
}

/// The session's Wayland input paths, connected on first use and kept: the virtual
/// keyboard for text and navigation keys, and (for libei, or where uinput is not this
/// user's) a `wdotool` backend for the pointer and named keys.
pub struct Wayland {
    keyboard: VirtualKeyboard,
    backend: Mutex<Option<Result<Ready, String>>>,
}

impl Wayland {
    pub fn new() -> Self {
        Self { keyboard: VirtualKeyboard::new(), backend: Mutex::new(None) }
    }

    /// Whether a Wayland socket is there to connect to at all.
    pub fn session_is_wayland() -> bool {
        if std::env::var_os("WAYLAND_DISPLAY").is_some() {
            return true;
        }
        // Started outside the session's environment (a systemd unit, a terminal that
        // lost it): the compositor's socket is still in the runtime directory.
        match std::env::var_os("XDG_RUNTIME_DIR") {
            Some(dir) => latest_wayland_socket(std::path::Path::new(&dir)).is_some(),
            None => false,
        }
    }

    /// Whether the desktop portal speaks libei (`ConnectToEIS`, interface version 4):
    /// the path GNOME 46+ and KDE Plasma 6 offer. Asked over D-Bus, with no dialog.
    pub async fn portal_speaks_libei() -> bool {
        let Ok(connection) = zbus::Connection::session().await else {
            return false;
        };
        let Ok(proxy) = zbus::Proxy::new(
            &connection,
            "org.freedesktop.portal.Desktop",
            "/org/freedesktop/portal/desktop",
            "org.freedesktop.portal.RemoteDesktop",
        )
        .await
        else {
            return false;
        };
        matches!(proxy.get_property::<u32>("version").await, Ok(v) if v >= 4)
    }

    /// Whether text can be typed as a keyboard in this session, as far as can be told
    /// without the portal's consent dialog: a wlroots compositor's protocol, or a
    /// portal that speaks libei.
    pub async fn typing_possible() -> Option<TextEngine> {
        if !Self::session_is_wayland() {
            return None;
        }
        Self::ensure_display_name();
        if VirtualKeyboard::new().available() {
            return Some(TextEngine::VirtualKeyboard);
        }
        if Self::portal_speaks_libei().await {
            return Some(TextEngine::Libei);
        }
        None
    }

    /// The `wdotool` backend for pointer and named keys, connecting on the first call:
    /// libei where the portal speaks it (that first call is its consent dialog, "Allow
    /// Phone Input to remote control this desktop?", once), else the wlroots pointer.
    /// A failure is kept for the life of the process.
    fn ready(&self) -> Result<Ready, String> {
        let mut slot = self.backend.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(result) = &*slot {
            return match result {
                Ok(ready) => Ok(ready.clone()),
                Err(e) => Err(e.clone()),
            };
        }
        let result = block_on(async {
            if !Self::session_is_wayland() {
                return Err("not a Wayland session".to_owned());
            }
            Self::ensure_display_name();
            if Self::portal_speaks_libei().await {
                return match build(BackendKind::Libei).await {
                    Ok(backend) => Ok((TextEngine::Libei, backend)),
                    Err(e) => Err(format!("libei through the desktop portal: {e}")),
                };
            }
            match virtual_pointer().await {
                Some(backend) => Ok((TextEngine::VirtualKeyboard, backend)),
                None => Err("the compositor offers neither libei nor the wlroots virtual-pointer protocol".to_owned()),
            }
        });
        *slot = Some(result.clone());
        result
    }

    /// Types [text] as a keyboard would, into the window that has the focus. `Ok(false)`:
    /// this session can't type these characters (libei, with text outside the PC's
    /// layout), so the text should go by the clipboard instead.
    pub fn type_text(&self, text: &str) -> Result<bool, String> {
        // Keys for the apps that take them (see `keys_for_focused_app`); a paste for the rest.
        if self.keys_for_focused_app() && self.keyboard.available() {
            self.keyboard.grow(text)?;
            return Ok(true);
        }
        let typed = {
            let (engine, backend) = self.ready()?;
            if !Self::types(engine, text) {
                return Ok(false);
            }
            // Newlines and tabs are keys, not characters.
            let mut run = String::new();
            for c in text.chars() {
                let key = match c {
                    '\n' | '\r' => Some("Return"),
                    '\t' => Some("Tab"),
                    _ => None,
                };
                if let Some(key) = key {
                    self.type_run(backend.clone(), &run)?;
                    run.clear();
                    self.call(backend.clone(), |b| async move { b.key(key, KeyDirection::PressRelease).await })?;
                } else {
                    run.push(c);
                }
            }
            self.type_run(backend, &run)?;
            true
        };
        Ok(typed)
    }

    fn type_run(&self, backend: Arc<dyn Backend>, run: &str) -> Result<(), String> {
        if run.is_empty() {
            return Ok(());
        }
        let run = run.to_owned();
        self.call(backend, |b| async move { b.type_text(&run, Duration::ZERO).await })
    }

    /// The compositor's id for the focused window, if it says.
    pub fn focused_app_id(&self) -> Option<String> {
        let (_, backend) = self.ready().ok()?;
        block_on(backend.active_window()).ok().flatten().and_then(|w| w.app_id)
    }

    /// Whether text for the focused window goes as keys rather than a paste.
    ///
    /// Terminals take keys and refuse Ctrl+V; Chromium-based apps take Ctrl+V and lose
    /// keys of a virtual keyboard. `PHONEINPUT_TYPE_KEYS=1` gives every app keys,
    /// `PHONEINPUT_PASTE=1` gives every app a paste; `PHONEINPUT_TYPE_APPS` lists the
    /// app ids (as the compositor names them, substrings) that get keys otherwise.
    pub fn keys_for_focused_app(&self) -> bool {
        if std::env::var_os("PHONEINPUT_TYPE_KEYS").is_some() {
            return true;
        }
        if std::env::var_os("PHONEINPUT_PASTE").is_some() {
            return false;
        }
        let app_id = match self.focused_app_id() {
            Some(app_id) => app_id,
            None => return false,
        };
        let app_id = app_id.to_ascii_lowercase();
        let terminals: Vec<String> = std::env::var("PHONEINPUT_TYPE_APPS")
            .unwrap_or_else(|_| TERMINAL_APP_IDS.join(","))
            .split(',')
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| !s.is_empty())
            .collect();
        terminals.iter().any(|t| app_id.contains(t))
    }

    /// Whether [engine] can type every character of [text].
    pub fn types(engine: TextEngine, text: &str) -> bool {
        text.chars().all(|c| match engine {
            TextEngine::VirtualKeyboard => !c.is_control() || c == '\n' || c == '\r' || c == '\t',
            // The compositor's keymap is the PC's layout: ASCII is on every one of them.
            TextEngine::Libei => (' '..='~').contains(&c) || c == '\n' || c == '\r' || c == '\t',
        })
    }

    /// Presses or releases a key by its X keysym name (`Return`, `Control_L`, `a`…).
    pub fn key(&self, keysym: &str, direction: KeyDirection) -> Result<(), String> {
        // Navigation keys have slots in the virtual keyboard; modifiers and the rest need a
        // keymap with them, which the `wdotool` backends bring.
        if direction == KeyDirection::PressRelease && matches!(keysym, "Return" | "Tab" | "BackSpace" | "Delete" | "Left" | "Right" | "Up" | "Down" | "Home" | "End" | "Prior" | "Next" | "Escape" | "space") && self.keyboard.available() {
            return self.keyboard.key(keysym);
        }
        let (_, backend) = self.ready()?;
        let keysym = keysym.to_owned();
        self.call(backend, move |b| async move { b.key(&keysym, direction).await })
    }

    /// Moves the pointer by whole pixels.
    pub fn move_mouse(&self, dx: i32, dy: i32) -> Result<(), String> {
        let (_, backend) = self.ready()?;
        self.call(backend, |b| async move { b.mouse_move(dx, dy, false).await })
    }

    /// Scrolls by notches.
    pub fn scroll(&self, dx: i32, dy: i32) -> Result<(), String> {
        // Both protocols carry one wheel notch as 15, as libinput does.
        let (dx, dy) = (dx as f64 * NOTCH, dy as f64 * NOTCH);
        let (_, backend) = self.ready()?;
        self.call(backend, move |b| async move { b.scroll(dx, dy).await })
    }

    /// Presses or releases a mouse button.
    pub fn button(&self, button: MouseButton, direction: KeyDirection) -> Result<(), String> {
        let (_, backend) = self.ready()?;
        self.call(backend, move |b| async move { b.mouse_button(button, direction).await })
    }

    fn call<T: Send + 'static, Fut>(
        &self,
        backend: Arc<dyn Backend>,
        operation: impl FnOnce(Arc<dyn Backend>) -> Fut,
    ) -> Result<T, String>
    where
        Fut: Future<Output = wdotool_core::Result<T>> + Send + 'static,
    {
        block_on(operation(backend)).map_err(|e| e.to_string())
    }

    /// `wayland-client` connects to `$WAYLAND_DISPLAY`, or `wayland-0` without it; a
    /// session whose socket has another number needs the name.
    fn ensure_display_name() {
        if std::env::var_os("WAYLAND_DISPLAY").is_some() {
            return;
        }
        if let Some(dir) = std::env::var_os("XDG_RUNTIME_DIR") {
            if let Some(name) = latest_wayland_socket(std::path::Path::new(&dir)) {
                // Safety: a process-wide setting, written before the one connection is made.
                unsafe { std::env::set_var("WAYLAND_DISPLAY", name) };
            }
        }
    }
}

/// The name of the newest `wayland-N` socket in a runtime directory.
fn latest_wayland_socket(dir: &std::path::Path) -> Option<String> {
    let mut newest: Option<(std::time::SystemTime, String)> = None;
    for entry in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        let Some(number) = name.strip_prefix("wayland-") else { continue };
        if number.is_empty() || !number.bytes().all(|b| b.is_ascii_digit()) {
            continue;
        }
        let Ok(modified) = entry.metadata().and_then(|m| m.modified()) else { continue };
        if newest.as_ref().is_none_or(|(time, _)| modified > *time) {
            newest = Some((modified, name));
        }
    }
    newest.map(|(_, name)| name)
}

/// Apps that take keys rather than a paste: terminals, by the ids compositors give them
/// (matched as substrings, so "kitty" covers "kitty", and "term" the many "*terminal*"s).
const TERMINAL_APP_IDS: &[&str] = &[
    "kitty", "foot", "alacritty", "wezterm", "ghostty", "term", "console", "tty", "xterm", "st", "tilix",
    "terminator", "yakuake", "guake", "kitty", "warp", "tabby", "hyper", "rio", "contour",
];

/// One wheel notch, in the units `wl_pointer.axis` and libei's scroll carry.
const NOTCH: f64 = 15.0;

/// Runs an async operation from the synchronous code the core calls (a blocking-pool
/// thread), or from a plain thread.
pub(crate) fn block_on<F: Future>(future: F) -> F::Output {
    match tokio::runtime::Handle::try_current() {
        Ok(handle) => tokio::task::block_in_place(|| handle.block_on(future)),
        Err(_) => tokio::runtime::Builder::new_current_thread().enable_all().build().expect("runtime").block_on(future),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_layout_types_ascii_only_libei_types() {
        assert!(Wayland::types(TextEngine::Libei, "Hello, world! 100%"));
        assert!(!Wayland::types(TextEngine::Libei, "你好"));
        assert!(!Wayland::types(TextEngine::Libei, "café"));
        assert!(Wayland::types(TextEngine::VirtualKeyboard, "你好, café 🎉"));
        assert!(!Wayland::types(TextEngine::VirtualKeyboard, "a\u{1}b"));
    }

    #[test]
    fn newest_socket_wins() {
        let dir = std::env::temp_dir().join(format!("phone-input-wayland-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("wayland-0"), "").unwrap();
        std::fs::write(dir.join("wayland-1.lock"), "").unwrap();
        std::thread::sleep(std::time::Duration::from_millis(20));
        std::fs::write(dir.join("wayland-12"), "").unwrap();
        assert_eq!(latest_wayland_socket(&dir).as_deref(), Some("wayland-12"));
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
