#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Phone Input for PC injects through /dev/uinput: let the `input` group write it.
set -e
RULE="/usr/lib/Phone Input/60-phone-input-uinput.rules"
if [ -f "$RULE" ]; then
  cp "$RULE" /etc/udev/rules.d/60-phone-input-uinput.rules
  udevadm control --reload 2>/dev/null || true
  udevadm trigger --subsystem-match=misc 2>/dev/null || true
fi
echo "Phone Input for PC: to inject input, add yourself to the 'input' group:  sudo usermod -aG input \$USER"
exit 0
