# Phone Input for PC

The PC side of [Phone Input](https://github.com/leido/phone-input): it takes
touchpad and keyboard input from the Android app over NectarLink's encrypted
QUIC link and puts it on this computer's keyboard and mouse. It links the
NectarLink core (MPL-2.0) as a library but **does not need the NectarLink
desktop app**.

- **Pairing is consent.** Start it, scan the QR code it prints with the phone
  app (*Add a computer › Scan*); that phone may then send input. Nothing to
  click on the PC.
- **Input injection**: Linux through a virtual `/dev/uinput` device (works on
  X11 and every Wayland compositor, no portal prompt); Windows and macOS
  through the platform's own input API (`enigo`).
- **Text** goes to the PC as it is typed on the phone, and the PC types it as a
  keyboard would — through whatever this desktop offers, tried in this order:

  | Session | Text is typed through | Characters |
  | --- | --- | --- |
  | Wayland, wlroots compositor (Sway, Hyprland, niri, river, Wayfire, labwc) | the compositor's virtual-keyboard protocol with a fixed keymap (ASCII and the commonest Chinese characters), else pasted | ASCII and common Chinese typed; other text pasted |
  | Wayland, GNOME 46+ / KDE Plasma 6 / COSMIC | libei through the desktop portal (one "allow remote control" dialog, remembered) | the PC's keyboard layout — ASCII; other text (Chinese…) is pasted when you pause |
  | Wayland without either, X11 | nothing types as a keyboard | everything is pasted when you pause |
  | Windows, macOS | the platform's input API | any |

  The wlroots path is this client's own (`src/virtual_keyboard.rs`): real X keysyms
  (Chromium drops the generic `U0061` spelling of "a"), keycodes below 255, and a
  keymap that is set once and never changes while the receiver runs — Chromium
  loses keys for a while after any keymap change, however long one waits. Text the
  keymap lacks is pasted, with the clipboard's previous content put back afterwards. GNOME/KDE's libei and the pointer fallback are `wdotool-core`.
  `phone-input-pc info` says which one a machine gets, `phone-input-pc type "text"`
  tries it, and `phone-input-pc type-pieces a b c` types each argument as the phone
  sends it — for seeing dropped keys. With *Type live* off in the phone's settings, the phone
  buffers the text and sends it whole instead (by paste, or key by key).
- **Gestures** map to what the compositor would do for its own touchpad (see
  the table below); the combos are the usual ones and may need adjusting to
  your window manager's keybindings.

## Two front ends

- **Desktop app** (`phone-input-pc-gui`, [gui/](gui/)): a window with the pairing
  QR code, the phones and a log, and a **tray icon** that is grey with no phone
  and blue while one is online (click it to show the window; the menu has
  *Show window* and *Quit*). Built with Tauri; the installers (a Linux .deb that depends on
  WebKitGTK, a Windows .exe, a macOS .dmg) come out of the GitHub Actions build.
- **Command line** (`phone-input-pc`): the same receiver in a terminal, the QR
  code printed as characters. For servers and scripts.

Both use the same identity (`~/.local/share/phone-input-pc/`), so a phone paired
with one works with the other — run one at a time (they would otherwise both
listen for it).

## Run

```
phone-input-pc          # terminal
phone-input-pc-gui      # window + tray
phone-input-pc info     # how text will be typed here, and whether mouse/keys have a device
phone-input-pc type "Hello"   # types into the focused window, as the phone would
```

It prints the pairing QR code, then logs the phones that pair and connect.
Ctrl+C quits. Data (identity, pairings) lives in
`~/.local/share/phone-input-pc/` (or the platform's local-data dir).

Linux needs write access to `/dev/uinput`: the `.deb` installs a udev rule
that gives it to the `input` group — `sudo usermod -aG input $USER`, then log
out and back in. On a firewall, let UDP in for this program (it listens on a
random port; NectarLink's installer does this for its own app).

### Gestures (defaults)

| Phone | Linux | Windows | macOS |
|---|---|---|---|
| Search | Super | Win+S | Super |
| Notifications | Super+V | Win+N | Super+V |
| Task view / show desktop | Super / Super+D | Win+Tab / Win+D | Ctrl+Up / F11 |
| Switch apps (hold) | Alt+Tab / Alt+Shift+Tab | the same | the same |
| Switch desktop | Ctrl+Alt+←/→ | Ctrl+Win+←/→ | Ctrl+←/→ |
| Zoom | Ctrl+wheel | Ctrl+wheel | Ctrl+wheel |

## Build

Needs Rust 1.100 and the `nectarlink` submodule next to this directory:

```
git submodule update --init
cargo build --release            # in pc-client/
```

License: GPL-3.0-or-later (the core it links is MPL-2.0).
