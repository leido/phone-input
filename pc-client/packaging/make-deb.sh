#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds a .deb for phone-input-pc from a built binary: make-deb.sh <binary> <version> <output.deb>
set -eu
BIN="$1"; VERSION="$2"; OUT="$3"
ROOT="$(mktemp -d)"
ARCH="$(dpkg --print-architecture 2>/dev/null || uname -m)"
mkdir -p "$ROOT/usr/bin" "$ROOT/etc/udev/rules.d" "$ROOT/DEBIAN"
cp "$BIN" "$ROOT/usr/bin/phone-input-pc"
cp "$(dirname "$0")/60-phone-input-uinput.rules" "$ROOT/etc/udev/rules.d/60-phone-input-uinput.rules"
cat > "$ROOT/DEBIAN/control" <<CTRL
Package: phone-input-pc
Version: ${VERSION}
Section: utils
Priority: optional
Architecture: ${ARCH}
Maintainer: leido
Depends: libc6, libwayland-client0, libxkbcommon0
Description: Phone Input for PC: takes touchpad and keyboard input from the Phone Input Android app
 Uses the NectarLink protocol (GPL-3.0-or-later app; MPL-2.0 core). Shows a pairing
 QR code in the terminal. Members of the `input` group may inject input.
CTRL
cat > "$ROOT/DEBIAN/postinst" <<POST
#!/bin/sh
set -e
echo "Phone Input for PC: add yourself to the 'input' group to inject input:  sudo usermod -aG input \$USER"
echo "then log out and back in (or run: sudo udevadm control --reload && sudo udevadm trigger)."
POST
chmod 755 "$ROOT/DEBIAN/postinst"
dpkg-deb --build --root-owner-group -Zxz "$ROOT" "$OUT"
rm -rf "$ROOT"
echo "built $OUT"
