#!/bin/sh
# Runs 5 minutes after power on. A trial boot (tryboot) that has not reached
# boot-complete.target by then is stuck somewhere before the health check,
# for example in a service that waits forever. Reboot, so the firmware goes
# back to the committed slot. A normal boot is left alone.
set -u

TRYBOOT=$(od -An -tu4 --endian=big /proc/device-tree/chosen/bootloader/tryboot | tr -d ' ')
[ "$TRYBOOT" = 1 ] || exit 0
systemctl is-active --quiet boot-complete.target && exit 0

echo "trial boot did not complete in time, rebooting to the committed slot" >&2
systemctl --no-block reboot
