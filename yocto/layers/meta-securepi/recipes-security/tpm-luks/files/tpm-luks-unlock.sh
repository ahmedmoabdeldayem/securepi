#!/bin/sh
set -e

. /usr/lib/securepi/tpm-luks-common.sh
. /usr/lib/securepi/device-secret.sh
# mdev on this image doesn't post the dm uevent semaphore, and without this
# cryptsetup hangs indefinitely waiting for a udev event that never arrives
export DM_DISABLE_UDEV=1

DEV=/dev/mmcblk0p6
WORKDIR=$(mktemp -d /tmp/tpm-luks.XXXXXX)
cleanup() {
    rm -rf "$WORKDIR"
    tpm2_flushcontext --transient-object 2>/dev/null || true
}
trap cleanup EXIT

tpm2_createprimary -C o -g sha256 -G ecc -c "$WORKDIR/primary.ctx"

# The copy of the key sealed for the slot that booted
SLOT=$(booted_slot)
tpm2_nvread -C o "$(nv_pub "$SLOT")" > "$WORKDIR/sealed.pub"
tpm2_nvread -C o "$(nv_priv "$SLOT")" > "$WORKDIR/sealed.priv"

tpm2_load -C "$WORKDIR/primary.ctx" \
    -u "$WORKDIR/sealed.pub" \
    -r "$WORKDIR/sealed.priv" \
    -c "$WORKDIR/sealed.ctx"

# -c primary.ctx makes this a SALTED session: the Pi sends the TPM a random salt
# encrypted to the TPM's public key, so both derive a shared session key an SPI
# bus sniffer can't compute. --enable-encrypt then makes the TPM AES-encrypt the
# unseal RESPONSE (the 64-byte LUKS key) on the wire. Without this the key crosses
# the SPI bus in clear text and a logic analyzer recovers it from one boot.
tpm2_startauthsession -S "$WORKDIR/pol.ctx" --policy-session -c "$WORKDIR/primary.ctx"
tpm2_sessionconfig "$WORKDIR/pol.ctx" --enable-encrypt
# PCR 8 is extended by tpm-measure-boot.service with the firmware-verified boot.img
# digest, secure-boot flags and EEPROM version. PCRs 0-7 stay zero on RPi5.
tpm2_policypcr -S "$WORKDIR/pol.ctx" -l sha256:8

tpm2_unseal -c "$WORKDIR/sealed.ctx" -p "session:$WORKDIR/pol.ctx" -o "$WORKDIR/key"
tpm2_flushcontext "$WORKDIR/pol.ctx"

# The passphrases reach cryptsetup on a pipe: it runs in the SELinux domain
# lvm_t, which may not read files in /tmp
open_data() {
    cat "$1" | cryptsetup luksOpen "$DEV" securedata --key-file=-
}

if ! bind_to_device "$WORKDIR/key" "$WORKDIR/bound"; then
    echo "No device secret in OTP: the data partition depends on the TPM only"
    open_data "$WORKDIR/key"
elif open_data "$WORKDIR/bound"; then
    # An update has to be able to fall back to a release that only knows the
    # TPM's key. Once it is committed, the other slot has no sealed key left.
    case "$SLOT" in A) OTHER=B ;; *) OTHER=A ;; esac
    if ! tpm2_nvreadpublic "$(nv_priv "$OTHER")" >/dev/null 2>&1; then
        retire_unbound_keys "$DEV" "$WORKDIR/bound" ||
            echo "Keyslots that are not bound to this board could not be removed" >&2
    fi
else
    # Provisioned before the device secret existed: add the bound passphrase
    open_data "$WORKDIR/key"
    if cat "$WORKDIR/key" "$WORKDIR/bound" | cryptsetup luksAddKey --batch-mode \
        --key-file=- --keyfile-size="$(wc -c < "$WORKDIR/key")" "$DEV" -; then
        echo "Data partition bound to this board"
    else
        echo "Binding the data partition to this board failed" >&2
    fi
fi

mkdir -p /run/securedata
mount -o nosuid,nodev,noexec /dev/mapper/securedata /run/securedata
