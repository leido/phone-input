// SPDX-License-Identifier: GPL-3.0-or-later
//! Linux, wlroots compositors: text through `zwp_virtual_keyboard_v1`.
//!
//! The protocol lets a client bring its own keymap, so any character can be a
//! key. The keymap starts as navigation keys, printable ASCII and the most common
//! Chinese characters, and grows when a text brings characters it lacks ([grow]).
//!
//! Who gets keys and who gets a paste is decided in `wayland.rs`: terminals take
//! keys (they refuse Ctrl+V), Chromium-based apps get a paste, for they lose
//! keys of a virtual keyboard however it is driven. Keys are written as real X
//! keysyms (`xkb_utf32_to_keysym`), which Chromium insists on, and the keycodes
//! stay below 255, where every application's tables reach.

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

/// The keymap's keycode range: xkb's minimum to 255, where every application's keycode
/// tables reach (Chromium misreads higher ones).
const FIRST_KEYCODE: u32 = 8;
const LAST_KEYCODE: u32 = 255;

/// The most common Chinese characters, as many as fit after the fixed keys and ASCII:
/// the keymap is fixed for the session, and these are what it can type of Chinese.
const COMMON_CJK: &str = "的一是不了在人有我他这个上们中来到时大地为子你说生国年着就那和要她出也得里后自以会家可下而过天去能对小多然于心学么之都好看起发当没成只如事把还用第样道想作种开美总从无情己面最女但现前些所同日手又行意动方期它头经长儿回位分爱老因很给名法间斯知世什两次使身者被高已亲其进此话常与活正感见明问力理尔点文几定本公特做外孩相西果走将月十实向声车全信重三机工物气每并别真打太新比才便夫再书部水像眼等体却加电主界门利海受听表德少克代员许稜先口由死安写性马光白或住难望教命花结乐色更拉东神记处让母父应直字场平报友关放至张认接告入笑内英军候民岁往何度山觉路带万男边风解叫任金快原吃妈变通师立象数四失满战远格士音轻目条呢病始达深完今提求清王化空业思切怎非找片罗钱吗语元喜曾离飞科言干流欢约各即指合反题必该论交终林请医晚制球决传画保读运及则房早院量苦火布品近坐产答星精视五连司巴奇管类未朋且婚台夜青北队久乎越观落尽形影红爸百令周吧识步希亚术留市半热送兴造谈容极随演收首根讲整式取照办强石古华拿计您装似足双妻尼转诉米称丽客南领节衣站黑刻统断福城故历惊脸选包紧争另建维绝树系伤示愿持千史谁准联妇纪基买志静阿诗独复痛消算置竟跑忙兰玩亡哈备段楚险吉伦姆楼李杰律派兹威戴萨佛乔琳";

/// After the keymap upload, before the first key: for the compositor to take it in.
const SETTLE: Duration = Duration::from_millis(20);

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
        // Fixed keys, printable ASCII, then the common Chinese characters, as many as fit.
        let mut slots: Vec<String> = FIXED.iter().map(|s| s.to_string()).collect();
        for c in (' '..='~').chain(COMMON_CJK.chars()) {
            let name = xkb::keysym_get_name(xkb::utf32_to_keysym(c as u32));
            if slots.len() < (LAST_KEYCODE - FIRST_KEYCODE + 1) as usize && !slots.contains(&name) {
                slots.push(name);
            }
        }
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

    /// Whether every character of [text] is a key of the keymap (newline and tab included).
    pub fn covers(&self, text: &str) -> bool {
        text.chars().all(|c| match c {
            '\n' | '\r' => true,
            '\t' => true,
            c if c.is_control() => true,
            c => self.with(|session| Ok(session.index.contains_key(&xkb::keysym_get_name(xkb::utf32_to_keysym(c as u32))))).unwrap_or(false),
        })
    }

    /// Types [text] into the focused window, growing the keymap for characters it lacks
    /// (one change for all of them); characters the keymap lacks are typed too.
    pub fn grow(&self, text: &str) -> Result<(), String> {
        let names: Vec<String> = text
            .chars()
            .filter_map(|c| match c {
                '\n' | '\r' => Some("Return".to_owned()),
                '\t' => Some("Tab".to_owned()),
                c if c.is_control() => None,
                c => Some(xkb::keysym_get_name(xkb::utf32_to_keysym(c as u32))),
            })
            .collect();
        self.with(|session| session.add_all(&names))?;
        self.type_text(text)
    }

    /// Types [text] into the focused window: characters as keys of the keymap, newline as
    /// Return, tab as Tab; other control characters are left out. Characters the keymap
    /// lacks are left out too (see [covers] and [grow]).
    pub fn type_text(&self, text: &str) -> Result<(), String> {
        self.with(|session| {
            let mut keycodes = Vec::with_capacity(text.len());
            for c in text.chars() {
                let keycode = match c {
                    '\n' | '\r' => Some(session.index["Return"]),
                    '\t' => Some(session.index["Tab"]),
                    c if c.is_control() => None,
                    c => {
                        let name = xkb::keysym_get_name(xkb::utf32_to_keysym(c as u32));
                        session.index.get(&name).copied()
                    }
                };
                if let Some(keycode) = keycode {
                    keycodes.push(keycode);
                }
            }
            for keycode in keycodes {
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
    /// Gives every name in [names] a slot, with one keymap change for all of them (and
    /// a pause before a key goes out, for the focused app to take the new keymap in).
    fn add_all(&mut self, names: &[String]) -> Result<(), String> {
        let missing: Vec<&String> = names.iter().filter(|n| !self.index.contains_key(n.as_str())).collect();
        if missing.is_empty() {
            return Ok(());
        }
        // Full: the pre-populated Chinese characters make room (they return as typed).
        let keep = FIXED.len() + 95;
        if self.slots.len() + missing.len() > (LAST_KEYCODE - FIRST_KEYCODE + 1) as usize {
            self.slots.truncate(keep);
            self.index.retain(|_, code| *code < FIRST_KEYCODE + keep as u32);
        }
        for name in &missing {
            self.slots.push((*name).clone());
            self.index.insert((*name).clone(), FIRST_KEYCODE + self.slots.len() as u32 - 1);
        }
        let slots = self.slots.clone();
        self.install(&slots)?;
        self.settle();
        Ok(())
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
    fn the_session_keymap_fits_and_compiles() {
        let mut slots: Vec<String> = FIXED.iter().map(|s| s.to_string()).collect();
        for c in (' '..='~').chain(COMMON_CJK.chars()) {
            let name = xkb::keysym_get_name(xkb::utf32_to_keysym(c as u32));
            if slots.len() < (LAST_KEYCODE - FIRST_KEYCODE + 1) as usize && !slots.contains(&name) {
                slots.push(name);
            }
        }
        let text = keymap_text(&slots).unwrap();
        assert!(text.contains("<K247> = 255;") || !text.contains("<K248>"));
        compile(&text).unwrap();
        // Every common character made it in, or the range is full.
        let common: Vec<_> = COMMON_CJK.chars().map(|c| xkb::keysym_get_name(xkb::utf32_to_keysym(c as u32))).collect();
        assert!(common.iter().all(|n| slots.contains(n)) || slots.len() == (LAST_KEYCODE - FIRST_KEYCODE + 1) as usize);
    }
}
