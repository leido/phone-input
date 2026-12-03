# Phone Input

**Your phone as the touchpad and keyboard of your PC.** Two modes, nothing else:
a Windows-precision touchpad, and a keyboard panel that types straight into the
PC's focused window. Open, drag, tap, type.

Built on [NectarLink](https://github.com/thtbee/nectarlink)'s Rust core
(`nectarlink-core`, MPL-2.0) over its encrypted QUIC link, so it pairs with the
**existing NectarLink PC app** — nothing new to install on the computer, and
the PC's own consent (`remote_input`) governs what this phone may do.

Design: [`docs/DESIGN.md`](docs/DESIGN.md) (v0.2) · Visual mock-ups:
[`docs/mockups/index.html`](docs/mockups/index.html)

## What it does

| Mode | How | Gestures |
|---|---|---|
| **Touchpad** (default) | Drag on the pad | 1-finger move · tap = left click · double-tap-and-hold = drag · 2-finger scroll / tap = right click / pinch = zoom* · 3 fingers up/down = Task view / desktop, left/right = app switcher*, tap = Search* · 4 fingers left/right = virtual desktops*, tap = notifications* |
| **Keyboard** | Only via the ▼ at the bottom-right | The phone's own IME types into the PC (pinyin composition is not forwarded until it commits); `Esc Tab ← ↑ ↓ →`, latched `Ctrl Alt Shift Win`, a second page with `Home End PgUp PgDn Del 复制 粘贴 撤销`; the pad keeps the remaining space so the pointer stays reachable |
| **Full screen** | ⤢ at the top-right | Pad only: no ▼, no keyboard, system bars hidden — the pad can't trigger the system back gesture |

\* needs the PC to offer `input.gestures` (NectarLink on Windows/Linux).

Edge swipes that start on the pad never trigger the system back gesture
(`systemGestureExclusion`, with a settings fallback for OEMs that ignore it);
Back is digested in tiers — close keyboard › exit full screen › leave.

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
./gradlew :feature:test          # the pure-logic unit tests (64)
```

Gradle builds the core with `cargo ndk` (profile `android`: release
optimisations) and generates the Kotlin bindings with UniFFI from the built
library; both are generated sources, nothing generated is checked in. Build
for the emulator too with `-Pphoneinput.abis=arm64-v8a,x86_64`.

Install on the phone with `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## Pair

1. Install [NectarLink](https://github.com/thtbee/nectarlink/releases) on the PC and open its setup walkthrough (the QR code).
2. In Phone Input, tap **Add a computer › Scan QR code** and point the camera at the PC's screen. (Pasting the pairing link also works, and any camera app that opens `nectarlink://pair` links lands in Phone Input.)
3. The first time you control the PC, click **Allow** in NectarLink's prompt there (or turn on *Remote mouse, keyboard & Deck* in its Settings › Devices).

With one PC online, the app opens straight on the pad.

## Layout

```
feature/   pure Kotlin: the touchpad gesture state machine, typing diff + IME composition
           filtering, text chunking, input controller (modifiers, held buttons)
app/       Compose UI, the NectarLink core bridge, preferences
pc-client/ the PC receiver: Rust, links the same core, injects input, QR pairing
nectarlink/  submodule: the Rust core (MPL-2.0)
docs/      design document and mock-ups
.github/   the build: Android APK + PC packages for Linux/Windows/macOS
```

## The PC side

Two ways to have a PC that takes the input:

- **Phone Input for PC** ([`pc-client/`](pc-client/)) — this project's own
  receiver: a small Rust program that prints a pairing QR code in the
  terminal and injects keyboard and mouse input itself (`/dev/uinput` on
  Linux, the platform API on Windows/macOS). No NectarLink desktop app needed.
  Packages for Linux (.deb, tar), Windows and macOS come out of the GitHub
  Actions build; see [`pc-client/README.md`](pc-client/README.md).
- **NectarLink** desktop app — the full companion, which also accepts this
  phone's input once you allow it there.

## Does anything else have to run?

- **On the phone:** no. The core starts with the app; there is no service to
  start, and NectarLink's own Android app can't be borrowed — its exported
  AIDL service is for the *other* direction (a PC controlling the phone), and
  it offers no phone→PC input. Phone Input therefore carries its own copy of
  the core (~23 MB) and pairs with the PC as a device of its own.
- **On the PC:** Phone Input for PC, or the NectarLink app. Either accepts
  the input; with NectarLink its one-time `remote_input` consent is the only
  setup.

While Phone Input is in the background the PC may show it offline after a
while (Android parks cached apps); it is back the moment the app reopens.

## Privacy

No account, no cloud, no analytics. The camera is used only while the
pairing scanner is open. The microphone, camera, contacts, messages
and storage are never touched; the only permissions are local network, wake
lock and vibrate. Typed text is never logged (the protocol forbids it) and the
typing field lives in memory only.

## License

GPL-3.0-or-later, as NectarLink's Android app that parts of this derive from
(© Bee / thtbee). The Rust core is MPL-2.0 and linked as a library.
