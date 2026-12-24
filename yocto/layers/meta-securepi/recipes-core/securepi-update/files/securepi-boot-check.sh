#!/bin/sh
# Health check that gates boot-complete.target. RAUC's mark-good service runs
# after that target, so a tryboot slot is only committed when the security
# stack came up: measured boot, the TPM-unlocked data partition, OP-TEE,
# the firewall, SELinux enforcing, a read-only root, and a release that is not below the
# rollback floor. If this fails the slot stays uncommitted and the next
# reboot returns to the committed slot.
#
# On a trial boot (tryboot) a failure reboots right away, so an unattended
# device does not stay on the broken slot. On the committed slot it only
# reports: there is no better slot to go back to, and a reboot loop would
# make the problem harder to look at.
set -u

FAIL=0
fail() {
    echo "boot check failed: $*" >&2
    FAIL=1
}

for UNIT in tpm-reset tpm-measure-boot tpm-luks-unlock tpm-attest-provision \
        tee-supplicant@teepriv0 securepi-firewall; do
    systemctl is-active --quiet "$UNIT" || fail "$UNIT is not active"
done
[ "$(getenforce)" = Enforcing ] || fail "SELinux is not enforcing"
grep -q '^/dev/root / ext4 ro[, ]' /proc/mounts || fail "root filesystem is not read-only"
grep -q " /run/securedata " /proc/mounts || fail "/run/securedata is not mounted"
# A release older than the highest security version ever committed on this
# device must not become the running system again
SVN=$(sed -n 's/^SECUREPI_SECURITY_VERSION=//p' /etc/os-release | tr -d '"')
FLOOR=$(securepi-rollback-floor get)
[ "${SVN:-0}" -ge "$FLOOR" ] || fail "security version ${SVN:-0} is below the rollback floor $FLOOR"
# The updater itself: a release whose RAUC service cannot answer (for example
# because of its SELinux policy) could never be updated again, so it must not
# become the committed slot. This asks the service for the slot states, which
# also runs the bootloader backend.
timeout 60 rauc status >/dev/null 2>&1 || fail "the RAUC service does not answer"

if [ "$FAIL" = 0 ]; then
    echo "boot check passed"
    exit 0
fi
if [ "$(od -An -tu4 --endian=big /proc/device-tree/chosen/bootloader/tryboot | tr -d ' ')" = 1 ]; then
    echo "trial boot failed, rebooting to the committed slot" >&2
    systemctl --no-block reboot
fi
exit 1
