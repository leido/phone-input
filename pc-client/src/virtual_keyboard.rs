// SPDX-License-Identifier: GPL-3.0-or-later
//! Linux, wlroots compositors: text through `zwp_virtual_keyboard_v1`.
//!
//! The protocol lets a client bring its own keymap, so any character can be a
//! key. Two things make it reliable where `wtype`-style one-shot typing loses
//! characters (as the first attempt here did, in Chromium above all):
//!
//! - **Real keysyms.** Each character is written as its X keysym (`xkb_utf32_to_keysym`,
//!   then the name): `a`, `exclam`, `U4F60`. Chromium drops a key whose keysym is the
//!   generic `U0061` spelling of "a", which is what writing every character as `U…`
//!   produces.
//! - **One keymap that grows.** The keymap holds every character typed this session, so
//!   English needs a single keymap for good, and Chinese one change per new character
//!   rather than one per keystroke. After a change the client waits for the compositor
//!   (`roundtrip`) and a moment more: a key that arrives before the focused app has the
//!   new keymap is read with the old one and lost.
//!
//! Navigation keys have fixed slots, so Enter, Tab and the arrows go through here too.

#![cfg(target_os = "linux")]

use std::collections::HashMap;
use std::io::{Seek, SeekFrom, Write};
use std::os::fd::AsFd;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use wayland_client::protocol::{wl_keyboard, wl_registry, wl_seat};
use wayland_client::{Connection, Dispatch, QueueHandle};
use wayland_protocols_misc::zwp_virtual_keyboard_v1::client::zwp_virtual_keyboard_manager_v1::ZwpVirtualKeyboardManagerV1;
use wayland_protocols_misc::zwp_virtual_keyboard_v1::client::zwp_virtual_keyboard_v1::ZwpVirtualKeyboardV1;
use xkbcommon::xkb;

/// Keys by X keysym name that have a slot from the start, in this order.
const FIXED: &[&str] = &[
    "Return", "Tab", "BackSpace", "Delete", "Left", "Right", "Up", "Down", "Home", "End", "Prior", "Next", "Escape",
];

/// The keymap's keycode range (xkb's minimum; its maximum for a text keymap).
const FIRST_KEYCODE: u32 = 8;
const LAST_KEYCODE: u32 = 255;

/// After a keymap change, before the first key: for the focused app to take it over.
const SETTLE: Duration = Duration::from_millis(12);

/// A connection with its virtual keyboard, and what the keymap on it holds.
struct Session {
    conn: Connection,
    queue: std::cell::RefCell<wayland_client::EventQueue<State>>,
    state: std::cell::RefCell<State>,
    keyboard: ZwpVirtualKeyboardV1,
    /// Keysym names in keymap order: [FIXED], then characters as first typed.
    slots: Vec<String>,
    index: HashMap<String, u32>,
    started: Instant,
}

#[derive(Default)]
struct State {
    seat: Option<wl_seat::WlSeat>,
    manager: Option<ZwpVirtualKeyboardManagerV1>,
}

/// The session's virtual keyboard, connected on first use and kept.
pub struct VirtualKeyboard {
    session: Mutex<Option<Result<Session, String>>>,
}

impl VirtualKeyboard {
    pub fn new() -> Self {
        Self { session: Mutex::new(None) }
    }

    /// Connects and binds: `Err` when there is no Wayland session or the compositor
    /// does not offer the protocol (GNOME and KDE don't).
    fn connect() -> Result<Session, String> {
        let conn = Connection::connect_to_env().map_err(|e| format!("Wayland: {e}"))?;
        let mut queue = conn.new_event_queue::<State>();
        let qh = queue.handle();
        conn.display().get_registry(&qh, ());
        let mut state = State::default();
        queue.roundtrip(&mut state).map_err(|e| format!("Wayland registry: {e}"))?;
        let keyboard = match (&state.manager, &state.seat) {
            (Some(manager), Some(seat)) => manager.create_virtual_keyboard(seat, &qh, ()),
            _ => return Err("the compositor does not offer zwp_virtual_keyboard_v1".to_owned()),
        };
        let slots: Vec<String> = FIXED.iter().map(|s| s.to_string()).collect();
        let index = slots.iter().enumerate().map(|(i, s)| (s.clone(), FIRST_KEYCODE + i as u32)).collect();
        let mut session = Session {
            conn,
            queue: std::cell::RefCell::new(queue),
            state: std::cell::RefCell::new(state),
            keyboard,
            slots,
            index,
            started: Instant::now(),
        };
        session.set_keymap()?;
        Ok(session)
    }

    /// Whether a virtual keyboard can be had: connects on the first call and keeps the answer.
    pub fn available(&self) -> bool {
        self.with(|_| Ok(())).is_ok()
    }

    /// Runs [operation] on the session, connecting on the first call; a failed connection is
    /// kept as the answer.
    fn with<T>(&self, operation: impl FnOnce(&mut Session) -> Result<T, String>) -> Result<T, String> {
        let mut slot = self.session.lock().unwrap_or_else(|e| e.into_inner());
        if slot.is_none() {
            *slot = Some(Self::connect());
        }
        match slot.as_mut().expect("just set") {
            Ok(session) => operation(session),
            Err(e) => Err(e.clone()),
        }
    }

    /// Types [text] into the focused window: characters as keys of the keymap, newline as
    /// Return, tab as Tab. Every character arrives; control characters other than those two
    /// are left out.
    pub fn type_text(&self, text: &str) -> Result<(), String> {
        self.with(|session| {
            for c in text.chars() {
                let name = match c {
                    '\n' | '\r' => "Return".to_owned(),
                    '\t' => "Tab".to_owned(),
                    c if c.is_control() => continue,
                    c => xkb::keysym_get_name(xkb::utf32_to_keysym(c as u32)),
                };
                let keycode = session.keycode_for(&name)?;
                session.tap(keycode);
            }
            Ok(())
        })
    }

    /// Presses and releases a fixed key by keysym name (`Return`, `Left`…).
    pub fn key(&self, name: &str) -> Result<(), String> {
        self.with(|session| {
            let keycode = *session.index.get(name).ok_or_else(|| format!("no key {name} in the keymap"))?;
            session.tap(keycode);
            Ok(())
        })
    }
}

impl Session {
    /// The keycode of [name], changing the keymap when it has no slot yet (and letting the
    /// focused app take the new keymap in before the key itself goes out).
    fn keycode_for(&mut self, name: &str) -> Result<u32, String> {
        if let Some(code) = self.index.get(name) {
            return Ok(*code);
        }
        // Full: keep the fixed keys only (the keymap is rebuilt as needed from now on).
        if self.slots.len() as u32 >= LAST_KEYCODE - FIRST_KEYCODE + 1 {
            self.slots.truncate(FIXED.len());
            self.index.retain(|_, code| *code < FIRST_KEYCODE + FIXED.len() as u32);
        }
        self.slots.push(name.to_owned());
        let slots = self.slots.clone();
        self.install(&slots)?;
        self.index.insert(name.to_owned(), FIRST_KEYCODE + self.slots.len() as u32 - 1);
        self.settle();
        Ok(FIRST_KEYCODE + self.slots.len() as u32 - 1)
    }

    /// Uploads the keymap for [slots] and records it.
    fn install(&self, slots: &[String]) -> Result<(), String> {
        let text = keymap_text(slots)?;
        compile(&text)?;
        let bytes = text.as_bytes();
        let fd = rustix::fs::memfd_create("phone-input-keymap", rustix::fs::MemfdFlags::CLOEXEC | rustix::fs::MemfdFlags::ALLOW_SEALING)
            .map_err(|e| format!("memfd: {e}"))?;
        let mut file = std::fs::File::from(fd);
        file.write_all(bytes).and_then(|()| file.write_all(&[0])).map_err(|e| e.to_string())?;
        let _ = rustix::fs::fcntl_add_seals(file.as_fd(), rustix::fs::SealFlags::SHRINK | rustix::fs::SealFlags::GROW | rustix::fs::SealFlags::WRITE);
        file.seek(SeekFrom::Start(0)).map_err(|e| e.to_string())?;
        self.keyboard.keymap(wl_keyboard::KeymapFormat::XkbV1 as u32, file.as_fd(), bytes.len() as u32 + 1);
        self.conn.flush().map_err(|e| format!("Wayland: {e}"))?;
        // The fd goes with the request; the file can go once that is out.
        drop(file);
        Ok(())
    }

    fn set_keymap(&mut self) -> Result<(), String> {
        let slots = self.slots.clone();
        self.install(&slots)?;
        self.settle();
        Ok(())
    }

    /// Waits for the compositor to have applied the last keymap, then a little longer.
    fn settle(&self) {
        if let (Ok(mut queue), Ok(mut state)) = (self.queue.try_borrow_mut(), self.state.try_borrow_mut()) {
            let _ = queue.roundtrip(&mut state);
        }
        std::thread::sleep(SETTLE);
    }

    /// Presses and releases the key with xkb [keycode] (evdev + 8, as the protocol sends it).
    fn tap(&self, keycode: u32) {
        let time = self.started.elapsed().as_millis() as u32;
        self.keyboard.key(time, keycode - 8, 1);
        self.keyboard.key(time, keycode - 8, 0);
        let _ = self.conn.flush();
    }
}

/// The keymap: every slot one key of one level, no modifiers, self-contained (no `include`s,
/// so it compiles without the system's XKB data).
fn keymap_text(slots: &[String]) -> Result<String, String> {
    let mut out = String::new();
    out.push_str("xkb_keymap {\n  xkb_keycodes \"phoneinput\" {\n    minimum = 8;\n");
    use std::fmt::Write as _;
    writeln!(out, "    maximum = {};", FIRST_KEYCODE + slots.len() as u32).unwrap();
    for (i, name) in slots.iter().enumerate() {
        if !name.chars().all(|c| c.is_ascii_alphanumeric() || c == '_') {
            return Err(format!("{name:?} is not a keysym name"));
        }
        writeln!(out, "    <K{i}> = {};", FIRST_KEYCODE + i as u32).unwrap();
    }
    // `None` is xkb's name for "no modifier"; a key with one symbol takes the one-level type.
    out.push_str("  };\n  xkb_types \"phoneinput\" {\n    type \"ONE_LEVEL\" { modifiers = None; map[None] = Level1; level_name[Level1] = \"Any\"; };\n  };\n");
    out.push_str("  xkb_compat \"phoneinput\" { };\n  xkb_symbols \"phoneinput\" {\n");
    for (i, name) in slots.iter().enumerate() {
        writeln!(out, "    key <K{i}> {{ [ {name}] }};").unwrap();
    }
    out.push_str("  };\n};\n");
    Ok(out)
}

/// Compiles a keymap as the compositor will, catching what it would reject.
fn compile(text: &str) -> Result<xkb::Keymap, String> {
    let context = xkb::Context::new(xkb::CONTEXT_NO_FLAGS);
    xkb::Keymap::new_from_string(&context, text.to_owned(), xkb::KEYMAP_FORMAT_TEXT_V1, xkb::KEYMAP_COMPILE_NO_FLAGS)
        .ok_or_else(|| "xkbcommon rejects the keymap".to_owned())
}

impl Dispatch<wl_registry::WlRegistry, ()> for State {
    fn event(state: &mut Self, registry: &wl_registry::WlRegistry, event: wl_registry::Event, _: &(), _: &Connection, qh: &QueueHandle<Self>) {
        if let wl_registry::Event::Global { name, interface, version } = event {
            match interface.as_str() {
                "wl_seat" => state.seat = Some(registry.bind::<wl_seat::WlSeat, _, _>(name, version.min(7), qh, ())),
                "zwp_virtual_keyboard_manager_v1" => {
                    state.manager = Some(registry.bind::<ZwpVirtualKeyboardManagerV1, _, _>(name, version.min(1), qh, ()))
                }
                _ => {}
            }
        }
    }
}

impl Dispatch<wl_seat::WlSeat, ()> for State {
    // The seat's announcements (capabilities, name) are of no use here.
    fn event(_: &mut Self, _: &wl_seat::WlSeat, _: wl_seat::Event, _: &(), _: &Connection, _: &QueueHandle<Self>) {}
}
wayland_client::delegate_noop!(State: ZwpVirtualKeyboardManagerV1);
wayland_client::delegate_noop!(State: ZwpVirtualKeyboardV1);

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keymap_compiles_for_fixed_keys_and_text() {
        let mut slots: Vec<String> = FIXED.iter().map(|s| s.to_string()).collect();
        for c in "aA! é你好🎉\t\u{7f}".chars() {
            if c.is_control() {
                continue;
            }
            let name = xkb::keysym_get_name(xkb::utf32_to_keysym(c as u32));
            if !slots.contains(&name) {
                slots.push(name);
            }
        }
        let keymap = compile(&keymap_text(&slots).unwrap()).unwrap();
        // Each slot is one key of one level with its symbol: the keycode the session sends.
        let you = slots.iter().position(|s| s == "U4F60").unwrap() as u32 + FIRST_KEYCODE;
        let syms = keymap.key_get_syms_by_level(xkb::Keycode::new(you), 0, 0);
        assert_eq!(xkb::keysym_get_name(syms[0]), "U4F60");
        assert!(keymap.key_get_syms_by_level(xkb::Keycode::new(you), 0, 1).is_empty());
        assert_eq!(xkb::keysym_get_name(xkb::utf32_to_keysym('a' as u32)), "a");
        assert_eq!(xkb::keysym_get_name(xkb::utf32_to_keysym('!' as u32)), "exclam");
        assert_eq!(xkb::keysym_get_name(xkb::utf32_to_keysym(0x4F60)), "U4F60");
    }

    #[test]
    fn keymap_fills_the_code_range_without_exceeding_it() {
        let mut slots: Vec<String> = FIXED.iter().map(|s| s.to_string()).collect();
        for i in 0..(LAST_KEYCODE - FIRST_KEYCODE + 1 - slots.len() as u32) {
            slots.push(format!("U{:04X}", 0x4E00 + i));
        }
        let text = keymap_text(&slots).unwrap();
        assert!(text.contains("<K247> = 255;"));
        compile(&text).unwrap();
    }
}
