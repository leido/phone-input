// SPDX-License-Identifier: GPL-3.0-or-later
//! Puts the phone's input on this PC's keyboard and mouse.
//!
//! Linux: a virtual `/dev/uinput` device, which every compositor (X11 and
//! Wayland alike) reads like a real keyboard and mouse. Elsewhere: the
//! platform's own input API through `enigo`.

use std::sync::Mutex;

use nectarlink_core::{RemoteInput, TouchGesture};

use platform::Backend;
use nectarlink_protocol::messages::{ButtonAction, KeyMod, MouseButton};

/// A key as the protocol names it, resolved for this platform.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Key {
    Enter,
    Backspace,
    Tab,
    Escape,
    Space,
    Left,
    Up,
    Down,
    Right,
    Home,
    End,
    PageUp,
    PageDown,
    Delete,
    F(u8),
    Super,
    Ctrl,
    Alt,
    Shift,
    Char(char),
}

impl Key {
    /// Resolves a protocol key name; a single ASCII letter or digit is itself.
    pub fn resolve(name: &str) -> Option<Key> {
        let lower = name.trim().to_ascii_lowercase();
        Some(match lower.as_str() {
            "enter" | "return" => Key::Enter,
            "backspace" => Key::Backspace,
            "tab" => Key::Tab,
            "escape" | "esc" => Key::Escape,
            "space" => Key::Space,
            "left" => Key::Left,
            "up" => Key::Up,
            "down" => Key::Down,
            "right" => Key::Right,
            "home" => Key::Home,
            "end" => Key::End,
            "page_up" | "pageup" | "pgup" => Key::PageUp,
            "page_down" | "pagedown" | "pgdn" => Key::PageDown,
            "delete" | "del" => Key::Delete,
            "win" | "super" | "meta" | "cmd" | "command" => Key::Super,
            f if f.len() <= 3 && f.starts_with('f') && f[1..].parse::<u8>().is_ok() && (1..=12).contains(&f[1..].parse::<u8>().unwrap()) => {
                Key::F(f[1..].parse().unwrap())
            }
            _ => {
                let mut chars = name.chars();
                let c = chars.next()?;
                if chars.next().is_none() && c.is_ascii_alphanumeric() {
                    Key::Char(c.to_ascii_lowercase())
                } else {
                    return None;
                }
            }
        })
    }
}

pub struct Injector {
    inner: Mutex<State>,
}

struct State {
    backend: Option<Backend>,
    /// Sub-pixel remainder of pointer motion and scroll notches, carried to the next event.
    rem_x: f32,
    rem_y: f32,
    rem_scroll_x: f32,
    rem_scroll_y: f32,
    /// The app switcher: Alt is held from the first step until "done".
    switcher: Option<Switcher>,
}

struct Switcher {
    previous: bool,
}

impl Injector {
    pub fn new() -> Self {
        Self { inner: Mutex::new(State::new()) }
    }

    pub fn apply(&self, input: RemoteInput) -> Result<(), String> {
        let mut s = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        match input {
            RemoteInput::Move { dx, dy } => s.move_by(dx, dy),
            RemoteInput::Button { button, action } => s.button(button, action),
            RemoteInput::Scroll { dx, dy } => s.scroll(dx, dy),
            RemoteInput::Key { key, mods } => s.key(&key, &mods),
            other => {
                tracing::debug!("ignoring {other:?}");
                Ok(())
            }
        }
    }

    /// What the PC's own touchpad would do for this gesture (see `docs/protocol/remote.md` §3.2).
    pub fn gesture(&self, gesture: TouchGesture) -> Result<(), String> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner()).gesture(gesture)
    }

    /// Text by way of the clipboard: exact for every character, whatever the keyboard layout.
    pub fn paste_text(&self, text: &str, clipboard: Option<&mut arboard::Clipboard>) -> Result<(), String> {
        {
            let mut s = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            s.release_all();
        }
        let clipboard = clipboard.ok_or("no clipboard")?;
        clipboard.set_text(text.to_owned()).map_err(|e| e.to_string())?;
        let mut s = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        let modifier = if cfg!(target_os = "macos") { Key::Super } else { Key::Ctrl };
        s.combo(&[modifier], Key::Char('v'), false)
    }
}

impl State {
    fn gesture(&mut self, gesture: TouchGesture) -> Result<(), String> {
        use TouchGesture::*;
        match gesture {
            Search => {
                if cfg!(target_os = "windows") {
                    self.combo(&[Key::Super], Key::Char('s'), false)
                } else {
                    self.tap(Key::Super)
                }
            }
            Notifications => {
                if cfg!(target_os = "windows") {
                    self.combo(&[Key::Super], Key::Char('n'), false)
                } else {
                    self.combo(&[Key::Super], Key::Char('v'), false)
                }
            }
            TaskView => {
                if cfg!(target_os = "macos") {
                    self.combo(&[Key::Ctrl], Key::Up, false)
                } else if cfg!(target_os = "windows") {
                    self.combo(&[Key::Super], Key::Tab, false)
                } else {
                    self.tap(Key::Super)
                }
            }
            ShowDesktop => {
                if cfg!(target_os = "macos") {
                    self.tap(Key::F(11))
                } else {
                    self.combo(&[Key::Super], Key::Char('d'), false)
                }
            }
            SwitcherNext => self.switcher_step(false),
            SwitcherPrevious => self.switcher_step(true),
            SwitcherDone => self.switcher_done(),
            DesktopNext => self.desktop_step(true),
            DesktopPrevious => self.desktop_step(false),
            ZoomIn => self.zoom(1),
            ZoomOut => self.zoom(-1),
        }
    }

}

impl State {
    fn new() -> Self {
        Self {
            backend: Backend::new().map_err(|e| tracing::error!("input device: {e}")).ok(),
            rem_x: 0.0,
            rem_y: 0.0,
            rem_scroll_x: 0.0,
            rem_scroll_y: 0.0,
            switcher: None,
        }
    }

    fn backend(&mut self) -> Result<&mut Backend, String> {
        self.backend.as_mut().ok_or_else(|| "no input device (on Linux: is /dev/uinput writable?)".to_owned())
    }

    fn move_by(&mut self, dx: f32, dy: f32) -> Result<(), String> {
        self.rem_x += dx;
        self.rem_y += dy;
        let whole_x = self.rem_x.trunc();
        let whole_y = self.rem_y.trunc();
        self.rem_x -= whole_x;
        self.rem_y -= whole_y;
        if whole_x != 0.0 || whole_y != 0.0 {
            self.backend()?.move_mouse(whole_x as i32, whole_y as i32)?;
        }
        Ok(())
    }

    fn scroll(&mut self, dx: f32, dy: f32) -> Result<(), String> {
        self.rem_scroll_x += dx;
        self.rem_scroll_y += dy;
        let whole_x = self.rem_scroll_x.trunc();
        let whole_y = self.rem_scroll_y.trunc();
        self.rem_scroll_x -= whole_x;
        self.rem_scroll_y -= whole_y;
        if whole_x != 0.0 || whole_y != 0.0 {
            self.backend()?.scroll(whole_x as i32, whole_y as i32)?;
        }
        Ok(())
    }

    fn button(&mut self, button: MouseButton, action: ButtonAction) -> Result<(), String> {
        use ButtonAction::*;
        match action {
            Down => self.backend()?.button_press(button),
            Up => self.backend()?.button_release(button),
            Click => self.backend()?.button_click(button),
        }
    }

    fn key(&mut self, name: &str, mods: &[KeyMod]) -> Result<(), String> {
        let modifiers: Vec<Key> = mods.iter().map(|m| Key::from(*m)).collect();
        let key = match Key::resolve(name) {
            Some(k) => k,
            None => return match name {
                "copy" => self.combo(&[Key::Ctrl], Key::Char('c'), false),
                "paste" => self.combo(&[Key::Ctrl], Key::Char('v'), false),
                "cut" => self.combo(&[Key::Ctrl], Key::Char('x'), false),
                "undo" => self.combo(&[Key::Ctrl], Key::Char('z'), false),
                "redo" => self.combo(&[Key::Ctrl], Key::Char('y'), false),
                "select_all" => self.combo(&[Key::Ctrl], Key::Char('a'), false),
                "task_view" => self.gesture(TouchGesture::TaskView),
                _ => {
                    tracing::debug!("unknown key {name}");
                    Ok(())
                }
            },
        };
        self.combo(&modifiers, key, false)
    }

    /// Presses [modifiers] down, taps [key] (twice with [double]), and lets the modifiers up.
    fn combo(&mut self, modifiers: &[Key], key: Key, double: bool) -> Result<(), String> {
        for m in modifiers {
            self.backend()?.key_press(*m)?;
        }
        self.backend()?.key_click(key)?;
        if double {
            self.backend()?.key_click(key)?;
        }
        for m in modifiers.iter().rev() {
            self.backend()?.key_release(*m)?;
        }
        Ok(())
    }

    fn tap(&mut self, key: Key) -> Result<(), String> {
        self.backend()?.key_click(key)
    }

    fn switcher_step(&mut self, previous: bool) -> Result<(), String> {
        match self.switcher.as_ref() {
            None => {
                self.backend()?.key_press(Key::Alt)?;
                if previous {
                    self.backend()?.key_press(Key::Shift)?;
                }
                self.switcher = Some(Switcher { previous });
            }
            Some(s) if s.previous != previous => {
                // Changed direction mid-way: Shift marks "previous".
                if previous {
                    self.backend()?.key_press(Key::Shift)?;
                } else {
                    self.backend()?.key_release(Key::Shift)?;
                }
                self.switcher = Some(Switcher { previous });
            }
            _ => {}
        }
        self.backend()?.key_click(Key::Tab)
    }

    fn switcher_done(&mut self) -> Result<(), String> {
        if let Some(s) = self.switcher.take() {
            if s.previous {
                self.backend()?.key_release(Key::Shift)?;
            }
            self.backend()?.key_release(Key::Alt)?;
        }
        Ok(())
    }

    fn desktop_step(&mut self, next: bool) -> Result<(), String> {
        let arrow = if next { Key::Right } else { Key::Left };
        if cfg!(target_os = "macos") {
            self.combo(&[Key::Ctrl], arrow, false)
        } else if cfg!(target_os = "windows") {
            self.combo(&[Key::Ctrl, Key::Super], arrow, false)
        } else {
            self.combo(&[Key::Ctrl, Key::Alt], arrow, false)
        }
    }

    fn zoom(&mut self, direction: i32) -> Result<(), String> {
        self.backend()?.key_press(Key::Ctrl)?;
        let r = self.scroll(0.0, direction as f32);
        self.backend()?.key_release(Key::Ctrl)?;
        r
    }

    fn release_all(&mut self) {
        if let Some(b) = self.backend.as_mut() {
            b.release_all();
        }
        self.switcher = None;
    }
}

impl From<KeyMod> for Key {
    fn from(m: KeyMod) -> Self {
        match m {
            KeyMod::Ctrl => Key::Ctrl,
            KeyMod::Alt => Key::Alt,
            KeyMod::Shift => Key::Shift,
            KeyMod::Win => Key::Super,
        }
    }
}

// ---- Linux: /dev/uinput ----

#[cfg(target_os = "linux")]
mod platform {
    use super::Key;
    use evdev::{AttributeSet, EventType, InputEvent, KeyCode, RelativeAxisCode};
    use evdev::uinput::VirtualDevice;
    use nectarlink_protocol::messages::MouseButton;

    pub struct Backend {
        device: VirtualDevice,
    }

    const KEYS: &[KeyCode] = &[
        KeyCode::KEY_ESC, KeyCode::KEY_1, KeyCode::KEY_2, KeyCode::KEY_3, KeyCode::KEY_4, KeyCode::KEY_5,
        KeyCode::KEY_6, KeyCode::KEY_7, KeyCode::KEY_8, KeyCode::KEY_9, KeyCode::KEY_0, KeyCode::KEY_MINUS,
        KeyCode::KEY_EQUAL, KeyCode::KEY_BACKSPACE, KeyCode::KEY_TAB, KeyCode::KEY_Q, KeyCode::KEY_W,
        KeyCode::KEY_E, KeyCode::KEY_R, KeyCode::KEY_T, KeyCode::KEY_Y, KeyCode::KEY_U, KeyCode::KEY_I,
        KeyCode::KEY_O, KeyCode::KEY_P, KeyCode::KEY_LEFTBRACE, KeyCode::KEY_RIGHTBRACE, KeyCode::KEY_ENTER,
        KeyCode::KEY_LEFTCTRL, KeyCode::KEY_A, KeyCode::KEY_S, KeyCode::KEY_D, KeyCode::KEY_F, KeyCode::KEY_G,
        KeyCode::KEY_H, KeyCode::KEY_J, KeyCode::KEY_K, KeyCode::KEY_L, KeyCode::KEY_SEMICOLON,
        KeyCode::KEY_APOSTROPHE, KeyCode::KEY_GRAVE, KeyCode::KEY_LEFTSHIFT, KeyCode::KEY_BACKSLASH,
        KeyCode::KEY_Z, KeyCode::KEY_X, KeyCode::KEY_C, KeyCode::KEY_V, KeyCode::KEY_B, KeyCode::KEY_N,
        KeyCode::KEY_M, KeyCode::KEY_COMMA, KeyCode::KEY_DOT, KeyCode::KEY_SLASH, KeyCode::KEY_RIGHTSHIFT,
        KeyCode::KEY_KPASTERISK, KeyCode::KEY_LEFTALT, KeyCode::KEY_SPACE, KeyCode::KEY_CAPSLOCK,
        KeyCode::KEY_F1, KeyCode::KEY_F2, KeyCode::KEY_F3, KeyCode::KEY_F4, KeyCode::KEY_F5, KeyCode::KEY_F6,
        KeyCode::KEY_F7, KeyCode::KEY_F8, KeyCode::KEY_F9, KeyCode::KEY_F10, KeyCode::KEY_F11, KeyCode::KEY_F12,
        KeyCode::KEY_HOME, KeyCode::KEY_END, KeyCode::KEY_PAGEUP, KeyCode::KEY_PAGEDOWN, KeyCode::KEY_INSERT,
        KeyCode::KEY_DELETE, KeyCode::KEY_LEFT, KeyCode::KEY_RIGHT, KeyCode::KEY_UP, KeyCode::KEY_DOWN,
        KeyCode::KEY_LEFTMETA, KeyCode::KEY_RIGHTMETA, KeyCode::BTN_LEFT, KeyCode::BTN_RIGHT, KeyCode::BTN_MIDDLE,
    ];

    fn keycode(key: Key) -> KeyCode {
        match key {
            Key::Enter => KeyCode::KEY_ENTER,
            Key::Backspace => KeyCode::KEY_BACKSPACE,
            Key::Tab => KeyCode::KEY_TAB,
            Key::Escape => KeyCode::KEY_ESC,
            Key::Space => KeyCode::KEY_SPACE,
            Key::Left => KeyCode::KEY_LEFT,
            Key::Up => KeyCode::KEY_UP,
            Key::Down => KeyCode::KEY_DOWN,
            Key::Right => KeyCode::KEY_RIGHT,
            Key::Home => KeyCode::KEY_HOME,
            Key::End => KeyCode::KEY_END,
            Key::PageUp => KeyCode::KEY_PAGEUP,
            Key::PageDown => KeyCode::KEY_PAGEDOWN,
            Key::Delete => KeyCode::KEY_DELETE,
            Key::F(n) => match n {
                1 => KeyCode::KEY_F1, 2 => KeyCode::KEY_F2, 3 => KeyCode::KEY_F3, 4 => KeyCode::KEY_F4, 5 => KeyCode::KEY_F5, 6 => KeyCode::KEY_F6, 7 => KeyCode::KEY_F7,
                8 => KeyCode::KEY_F8, 9 => KeyCode::KEY_F9, 10 => KeyCode::KEY_F10, 11 => KeyCode::KEY_F11, _ => KeyCode::KEY_F12,
            },
            Key::Super => KeyCode::KEY_LEFTMETA,
            Key::Ctrl => KeyCode::KEY_LEFTCTRL,
            Key::Alt => KeyCode::KEY_LEFTALT,
            Key::Shift => KeyCode::KEY_LEFTSHIFT,
            Key::Char(c) => match c.to_ascii_lowercase() {
                '1' => KeyCode::KEY_1, '2' => KeyCode::KEY_2, '3' => KeyCode::KEY_3, '4' => KeyCode::KEY_4, '5' => KeyCode::KEY_5, '6' => KeyCode::KEY_6, '7' => KeyCode::KEY_7,
                '8' => KeyCode::KEY_8, '9' => KeyCode::KEY_9, '0' => KeyCode::KEY_0, 'a' => KeyCode::KEY_A, 'b' => KeyCode::KEY_B, 'c' => KeyCode::KEY_C, 'd' => KeyCode::KEY_D,
                'e' => KeyCode::KEY_E, 'f' => KeyCode::KEY_F, 'g' => KeyCode::KEY_G, 'h' => KeyCode::KEY_H, 'i' => KeyCode::KEY_I, 'j' => KeyCode::KEY_J, 'k' => KeyCode::KEY_K,
                'l' => KeyCode::KEY_L, 'm' => KeyCode::KEY_M, 'n' => KeyCode::KEY_N, 'o' => KeyCode::KEY_O, 'p' => KeyCode::KEY_P, 'q' => KeyCode::KEY_Q, 'r' => KeyCode::KEY_R,
                's' => KeyCode::KEY_S, 't' => KeyCode::KEY_T, 'u' => KeyCode::KEY_U, 'v' => KeyCode::KEY_V, 'w' => KeyCode::KEY_W, 'x' => KeyCode::KEY_X, 'y' => KeyCode::KEY_Y,
                _ => KeyCode::KEY_Z,
            },
        }
    }

    impl Backend {
        pub fn new() -> Result<Self, String> {
            let keys: AttributeSet<KeyCode> = KEYS.iter().copied().collect();
            let axes: AttributeSet<RelativeAxisCode> =
                [RelativeAxisCode::REL_X, RelativeAxisCode::REL_Y, RelativeAxisCode::REL_WHEEL, RelativeAxisCode::REL_HWHEEL].into_iter().collect();
            let device = VirtualDevice::builder()
                .map_err(|e| e.to_string())?
                .name("Phone Input")
                .with_keys(&keys)
                .map_err(|e| e.to_string())?
                .with_relative_axes(&axes)
                .map_err(|e| e.to_string())?
                .build()
                .map_err(|e| format!("{e} (on Linux the user must be able to write /dev/uinput: an udev rule or the input group)"))?;
            Ok(Self { device })
        }

        fn key_event(&mut self, code: KeyCode, down: bool) -> Result<(), String> {
            let value = if down { 1 } else { 0 };
            self.device.emit(&[InputEvent::new(EventType::KEY.0, code.0, value)]).map_err(|e| e.to_string())
        }

        pub fn move_mouse(&mut self, dx: i32, dy: i32) -> Result<(), String> {
            let mut events = Vec::new();
            if dx != 0 {
                events.push(InputEvent::new(EventType::RELATIVE.0, RelativeAxisCode::REL_X.0, dx));
            }
            if dy != 0 {
                events.push(InputEvent::new(EventType::RELATIVE.0, RelativeAxisCode::REL_Y.0, dy));
            }
            self.device.emit(&events).map_err(|e| e.to_string())
        }

        pub fn scroll(&mut self, dx: i32, dy: i32) -> Result<(), String> {
            let mut events = Vec::new();
            if dy != 0 {
                events.push(InputEvent::new(EventType::RELATIVE.0, RelativeAxisCode::REL_WHEEL.0, dy));
            }
            if dx != 0 {
                events.push(InputEvent::new(EventType::RELATIVE.0, RelativeAxisCode::REL_HWHEEL.0, dx));
            }
            self.device.emit(&events).map_err(|e| e.to_string())
        }

        pub fn button_click(&mut self, button: MouseButton) -> Result<(), String> {
            let code = match button {
                MouseButton::Left => KeyCode::BTN_LEFT,
                MouseButton::Right => KeyCode::BTN_RIGHT,
                MouseButton::Middle => KeyCode::BTN_MIDDLE,
            };
            self.key_event(code, true)?;
            self.key_event(code, false)
        }

        pub fn button_press(&mut self, button: MouseButton) -> Result<(), String> {
            let code = match button {
                MouseButton::Left => KeyCode::BTN_LEFT,
                MouseButton::Right => KeyCode::BTN_RIGHT,
                MouseButton::Middle => KeyCode::BTN_MIDDLE,
            };
            self.key_event(code, true)
        }

        pub fn button_release(&mut self, button: MouseButton) -> Result<(), String> {
            let code = match button {
                MouseButton::Left => KeyCode::BTN_LEFT,
                MouseButton::Right => KeyCode::BTN_RIGHT,
                MouseButton::Middle => KeyCode::BTN_MIDDLE,
            };
            self.key_event(code, false)
        }

        pub fn key_press(&mut self, key: Key) -> Result<(), String> {
            self.key_event(keycode(key), true)
        }

        pub fn key_release(&mut self, key: Key) -> Result<(), String> {
            self.key_event(keycode(key), false)
        }

        pub fn key_click(&mut self, key: Key) -> Result<(), String> {
            self.key_press(key)?;
            self.key_release(key)
        }

        pub fn release_all(&mut self) {
            for code in [KeyCode::KEY_LEFTCTRL, KeyCode::KEY_LEFTALT, KeyCode::KEY_LEFTSHIFT, KeyCode::KEY_LEFTMETA, KeyCode::BTN_LEFT] {
                let _ = self.key_event(code, false);
            }
        }
    }
}

// ---- Windows, macOS: enigo ----
//
// `Enigo` isn't `Send` (it holds a CoreGraphics event source on macOS), and the
// core calls from its own threads, so one is made per call: cheap enough at
// input rates.

#[cfg(not(target_os = "linux"))]
mod platform {
    use super::Key;
    use enigo::{Axis, Button, Coordinate, Direction, Enigo, Key as EKey, Keyboard, Mouse, Settings};
    use nectarlink_protocol::messages::MouseButton;

    pub struct Backend;

    fn ekey(key: Key) -> EKey {
        use EKey::*;
        match key {
            Key::Enter => Return,
            Key::Backspace => Backspace,
            Key::Tab => Tab,
            Key::Escape => Escape,
            Key::Space => Space,
            Key::Left => LeftArrow,
            Key::Up => UpArrow,
            Key::Down => DownArrow,
            Key::Right => RightArrow,
            Key::Home => Home,
            Key::End => End,
            Key::PageUp => PageUp,
            Key::PageDown => PageDown,
            Key::Delete => Delete,
            Key::F(2) => F2, Key::F(3) => F3, Key::F(4) => F4, Key::F(5) => F5, Key::F(6) => F6, Key::F(7) => F7,
            Key::F(8) => F8, Key::F(9) => F9, Key::F(10) => F10, Key::F(11) => F11, Key::F(12) => F12,
            Key::F(_) => F1,
            Key::Super => Meta,
            Key::Ctrl => Control,
            Key::Alt => Alt,
            Key::Shift => Shift,
            Key::Char(c) => Unicode(c),
        }
    }

    fn button(button: MouseButton) -> Button {
        match button {
            MouseButton::Left => Button::Left,
            MouseButton::Right => Button::Right,
            MouseButton::Middle => Button::Middle,
        }
    }

    impl Backend {
        pub fn new() -> Result<Self, String> {
            Ok(Self)
        }

        fn enigo(&self) -> Result<Enigo, String> {
            Enigo::new(&Settings::default()).map_err(|e| e.to_string())
        }

        pub fn move_mouse(&mut self, dx: i32, dy: i32) -> Result<(), String> {
            self.enigo()?.move_mouse(dx, dy, Coordinate::Rel).map_err(|e| e.to_string())
        }

        pub fn scroll(&mut self, dx: i32, dy: i32) -> Result<(), String> {
            let mut enigo = self.enigo()?;
            if dy != 0 {
                enigo.scroll(dy, Axis::Vertical).map_err(|e| e.to_string())?;
            }
            if dx != 0 {
                enigo.scroll(dx, Axis::Horizontal).map_err(|e| e.to_string())?;
            }
            Ok(())
        }

        pub fn button_click(&mut self, b: MouseButton) -> Result<(), String> {
            self.enigo()?.button(button(b), Direction::Click).map_err(|e| e.to_string())
        }

        pub fn button_press(&mut self, b: MouseButton) -> Result<(), String> {
            self.enigo()?.button(button(b), Direction::Press).map_err(|e| e.to_string())
        }

        pub fn button_release(&mut self, b: MouseButton) -> Result<(), String> {
            self.enigo()?.button(button(b), Direction::Release).map_err(|e| e.to_string())
        }

        pub fn key_press(&mut self, key: Key) -> Result<(), String> {
            self.enigo()?.key(ekey(key), Direction::Press).map_err(|e| e.to_string())
        }

        pub fn key_release(&mut self, key: Key) -> Result<(), String> {
            self.enigo()?.key(ekey(key), Direction::Release).map_err(|e| e.to_string())
        }

        pub fn key_click(&mut self, key: Key) -> Result<(), String> {
            self.enigo()?.key(ekey(key), Direction::Click).map_err(|e| e.to_string())
        }

        pub fn release_all(&mut self) {
            let Ok(mut enigo) = self.enigo() else { return };
            let _ = enigo.key(EKey::Control, Direction::Release);
            let _ = enigo.key(EKey::Alt, Direction::Release);
            let _ = enigo.key(EKey::Shift, Direction::Release);
            let _ = enigo.key(EKey::Meta, Direction::Release);
            let _ = enigo.button(Button::Left, Direction::Release);
        }
    }
}
