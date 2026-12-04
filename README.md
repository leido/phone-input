# Phone Input

[中文说明](README.zh-CN.md)

**Your phone as the touchpad and keyboard of your PC.** One screen: a
Windows-precision touchpad, and a keyboard that opens over it and types into
the PC's focused window. Open, drag, tap, type.

Built on [NectarLink](https://github.com/thtbee/nectarlink)'s Rust core
(`nectarlink-core`, MPL-2.0) over its encrypted QUIC link. The PC side is
either this project's own receiver or the **existing NectarLink PC app**.

Design: [`docs/DESIGN.md`](docs/DESIGN.md) · Visual mock-ups:
[`docs/mockups/index.html`](docs/mockups/index.html)

## What it does

| | How |
|---|---|
| **Touchpad** (the whole screen) | 1-finger drag moves · tap = left click · tap, then touch again and rest briefly = drag · 2 fingers: scroll, tap = right click, pinch = zoom* · 3 fingers up/down = Task view / desktop, left/right = app switcher*, tap = Search* · 4 fingers left/right = virtual desktops*, tap = notifications* |
| **Keyboard** | The keyboard button at the pad's corner opens the typing field, two rows of keys (`Esc Tab ← ↑ ↓ → ⋯` and `Ctrl Alt Shift Win ↵`) and the phone's own IME; the pad keeps the space between them. text goes to the PC as you type (or, with *Type live* off, **发送** sends the buffer); the IME's own hide button (or the back arrow) closes everything. |
| **Back arrow** (top-left) | Returns to the computer list. The system back gesture does the same; a back right after the system stole a pad gesture is swallowed. |

\* needs the PC to offer `input.gestures` (Phone Input for PC, NectarLink on Windows/Linux).

Settings: touchpad speed, handedness (mirrors the button and the key rows),
haptics, keep-awake, **scroll direction** (content follows the fingers, or a
mouse wheel's way), edge protection, **type live** (on: the PC types the text as it
arrives — on Linux through the compositor's own input protocols, see
[pc-client/README.md](pc-client/README.md); off: 发送 sends the buffer, by paste
or typed key by key), and Help.

Edge swipes that start on the pad never trigger the system back gesture: the
navigation bar is hidden while the pad is alone (Android lifts its 200 dp limit
on gesture exclusion only then), and the pad is excluded besides.

**Download:** the [Releases](https://github.com/leido/phone-input/releases) page has the
Android APK and the PC client for Linux, Windows and macOS; every build is also on the
[Actions](https://github.com/leido/phone-input/actions) tab.

## Build

Needs the Android SDK (platform 36, NDK 30), JDK 17+, and Rust with the Android
targets plus `cargo-ndk`:

```
rustup target add aarch64-linux-android
cargo install cargo-ndk
git submodule update --init      # the NectarLink core, pinned in .gitmodules
./gradlew assembleDebug          # → app/build/outputs/apk/debug/app-debug.apk
./gradlew :feature:test          # the pure-logic unit tests
```

Gradle builds the core with `cargo ndk` (profile `android`: release
optimisations) and generates the Kotlin bindings with UniFFI from the built
library; both are generated sources, nothing generated is checked in. Build
for the emulator too with `-Pphoneinput.abis=arm64-v8a,x86_64`. A release APK
is signed from `PHONEINPUT_KEYSTORE` / `PHONEINPUT_KEYSTORE_PASSWORD` when set,
with the debug key otherwise.

Install on the phone with `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## Pair

1. On the PC, start **Phone Input for PC** (it prints a QR code) or
   [NectarLink](https://github.com/thtbee/nectarlink/releases) and open its setup walkthrough.
2. In Phone Input, tap **Add a computer › Scan QR code** and point the camera at the screen. (Pasting the pairing link also works, and any camera app that opens `nectarlink://pair` links lands in Phone Input.)
3. With Phone Input for PC, pairing *is* the consent. With NectarLink, click **Allow** in its prompt the first time (or turn on *Remote mouse, keyboard & Deck* in its Settings › Devices).

With one PC online, the app opens straight on its pad.

## Layout

```
feature/   pure Kotlin: the touchpad gesture state machine, typing diff + IME composition
           filtering, text chunking, input controller (modifiers, held buttons), scroll direction
app/       Compose UI, the NectarLink core bridge, preferences
pc-client/ the PC receiver: Rust, links the same core, injects input; a terminal
           front end and a desktop app (Tauri: window + tray icon)
nectarlink/  submodule: the Rust core (MPL-2.0)
docs/      design document and mock-ups
.github/   the build: Android APK + PC packages for Linux/Windows/macOS
```

## The PC side

Two ways to have a PC that takes the input:

- **Phone Input for PC** ([`pc-client/`](pc-client/)) — this project's own
  receiver, as a **desktop app** (a window with the pairing QR code and the
  phones, plus a **tray icon** that shows whether a phone is online) or a
  **command-line** program. It injects keyboard and mouse input itself
  (`/dev/uinput` on Linux, the platform API on Windows/macOS); no NectarLink
  desktop app needed. Installers for Linux (.deb), Windows (.exe) and
  macOS (.dmg) come out of the GitHub Actions build; see [`pc-client/README.md`](pc-client/README.md).
- **NectarLink** desktop app — the full companion, which also accepts this
  phone's input once you allow it there.

## Does anything else have to run?

- **On the phone:** no. The core starts with the app; there is no service to
  start, and NectarLink's own Android app can't be borrowed — its exported
  AIDL service is for the *other* direction (a PC controlling the phone), and
  it offers no phone→PC input. Phone Input therefore carries its own copy of
  the core (~23 MB) and pairs with the PC as a device of its own.
- **On the PC:** Phone Input for PC, or the NectarLink app.

While Phone Input is in the background the PC may show it offline after a
while (Android parks cached apps); it is back the moment the app reopens.

## Privacy

No account, no cloud, no analytics. The camera is used only while the
pairing scanner is open. The microphone, contacts, messages and storage are
never touched; the only permissions are local network, camera, wake lock and
vibrate. Typed text is never logged (the protocol forbids it) and the typing
field lives in memory only.

## License

GPL-3.0-or-later, as NectarLink's Android app that parts of this derive from
(© Bee / thtbee). The Rust core is MPL-2.0 and linked as a library. The
license texts are in the app under Settings › About & licenses.
