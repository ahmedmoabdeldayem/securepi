#!/bin/sh
# Pull update check, run at boot and every 30 minutes by its timer. Asks the
# update server for the newest release and, when it is newer than the
# running one, installs its bundle and reboots into it as a trial boot.
#
# Server layout under UPDATE_URL (from /etc/securepi/update.conf):
#   version                    the newest release, for example 1.6
#   securepi-<version>.raucb   its bundle
#
# The server is not trusted: the bundle signature, the downgrade check and
# the rollback floor are all enforced by RAUC on the device. The version
# file only decides whether an install is attempted.
#
# A release that failed (refused by RAUC, or rolled back after its trial
# boot) is remembered on the data partition and not tried again, so a bad
# release on the server does not make the device reboot every 30 minutes.
set -u

CONF=/etc/securepi/update.conf
STATE=/run/securedata/update
UPDATE_URL=
[ -r "$CONF" ] && . "$CONF"
[ -n "$UPDATE_URL" ] || { echo "no UPDATE_URL in $CONF, update checks are off"; exit 0; }

# A trial boot is first committed or rolled back. The firmware flag stays set
# until the next reboot, also once the slot is committed, so RAUC decides
# whether the booted slot is still on trial.
TRYBOOT=$(od -An -tu4 --endian=big /proc/device-tree/chosen/bootloader/tryboot | tr -d ' ')
if [ "$TRYBOOT" = 1 ]; then
    SLOTS=$(rauc status --detailed --output-format=shell 2>/dev/null)
    BOOTED=$(echo "$SLOTS" | sed -n "s/^RAUC_SLOT_STATE_\([0-9]*\)='booted'$/\1/p")
    echo "$SLOTS" | grep -qx "RAUC_SLOT_BOOT_STATUS_${BOOTED:-x}='good'" ||
        { echo "trial boot, not checking for updates"; exit 0; }
fi

LATEST=$(wget -q -T 20 -O - "$UPDATE_URL/version" 2>/dev/null | head -n 1 | tr -d ' \r')
[ -n "$LATEST" ] || { echo "update server $UPDATE_URL not reachable"; exit 0; }
echo "$LATEST" | grep -Eq '^[0-9]+(\.[0-9]+){0,3}$' ||
    { echo "invalid version from the update server, ignoring it" >&2; exit 1; }
RUNNING=$(sed -n 's/^VERSION_ID=//p' /etc/os-release | tr -d '"')

# Newer means higher in the first differing field, missing fields count as 0
if ! awk -v a="$LATEST" -v b="$RUNNING" 'BEGIN {
        n = split(a, x, "."); m = split(b, y, "."); if (m > n) n = m
        for (i = 1; i <= n; i++) {
            if (x[i] + 0 > y[i] + 0) exit 0
            if (x[i] + 0 < y[i] + 0) exit 1
        }
        exit 1
    }'; then
    echo "running $RUNNING, server has $LATEST: up to date"
    exit 0
fi
if [ "$(cat "$STATE/attempted" 2>/dev/null)" = "$LATEST" ]; then
    echo "release $LATEST was tried before and did not stay, waiting for a newer one"
    exit 0
fi

echo "release $LATEST is newer than the running $RUNNING, installing it"
mkdir -p "$STATE"
echo "$LATEST" > "$STATE/attempted"
sync
if ! rauc install "$UPDATE_URL/securepi-$LATEST.raucb"; then
    echo "install of $LATEST failed, not trying it again" >&2
    exit 1
fi
echo "installed $LATEST, rebooting into it"
systemctl --no-block reboot
