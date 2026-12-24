#!/bin/sh
# RAUC pre-install handler: refuse bundles older than the running system, and
# bundles whose security version is below the rollback floor in the TPM.
#
# An old bundle still carries a valid signature, so without this check
# anyone able to start an install could bring back a release with known
# vulnerabilities, and the update would even get its own sealed data key.
# Reinstalling the running version stays possible. The floor also covers a
# device that was made to run an older slot: it remembers the highest
# security version ever committed, not just what is running now.
#
# The running version comes from os-release on the dm-verity protected root,
# the bundle version from the signed manifest of the mounted bundle. RAUC
# passes RAUC_MF_VERSION only to bundle hooks, not to system handlers.
set -eu

RUNNING=$(sed -n 's/^VERSION_ID=//p' /etc/os-release | tr -d '"')
MANIFEST="${RAUC_BUNDLE_MOUNT_POINT:-/nonexistent}/manifest.raucm"
BUNDLE=$(sed -n '/^\[update\]/,/^\[/s/^version=//p' "$MANIFEST" 2>/dev/null || true)
BUNDLE_SVN=$(sed -n '/^\[meta\.securepi\]/,/^\[/s/^security-version=//p' "$MANIFEST" 2>/dev/null || true)
FLOOR=$(securepi-rollback-floor get)

for V in "$RUNNING" "$BUNDLE"; do
    echo "$V" | grep -Eq '^[0-9]+(\.[0-9]+)*$' ||
        { echo "invalid version '$V', refusing the update" >&2; exit 1; }
done

# Compare dotted versions field by field, missing fields count as 0
if awk -v a="$BUNDLE" -v b="$RUNNING" 'BEGIN {
        n = split(a, x, "."); m = split(b, y, "."); if (m > n) n = m
        for (i = 1; i <= n; i++) {
            if (x[i] + 0 < y[i] + 0) exit 0
            if (x[i] + 0 > y[i] + 0) exit 1
        }
        exit 1
    }'; then
    echo "bundle version $BUNDLE is older than the running $RUNNING, refusing the downgrade" >&2
    exit 1
fi
echo "$BUNDLE_SVN" | grep -Eq '^[0-9]+$' ||
    { echo "invalid security version '$BUNDLE_SVN', refusing the update" >&2; exit 1; }
if [ "$BUNDLE_SVN" -lt "$FLOOR" ]; then
    echo "bundle security version $BUNDLE_SVN is below the rollback floor $FLOOR, refusing it" >&2
    exit 1
fi
echo "bundle version $BUNDLE (security version $BUNDLE_SVN), running $RUNNING, floor $FLOOR: allowed"
