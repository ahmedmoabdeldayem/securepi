#!/bin/sh
# Manage the per-slot sealed copies of the LUKS key for A/B updates.
#
#   tpm-luks-slot seal <slot>   seal the key to the PCR 8 value the slot's
#                               boot.img will produce, before it is booted
#   tpm-luks-slot drop <slot>   delete the slot's sealed copy
#
# PCR 8 is computed only from values that are known before the reboot (see
# tpm-measure-boot): the SHA-256 of boot.img, and the secure boot flags and
# EEPROM version, which an update of the root filesystem does not change. The
# prediction is first checked against the running slot: computed from its
# boot.img it must give the current PCR 8, or nothing is sealed.
#
# The key is unsealed with the running slot's copy, which only works while the
# PCR 8 of a genuine boot is in place, and travels over encrypted sessions only.
set -eu

. /usr/lib/securepi/tpm-luks-common.sh

WORKDIR=$(mktemp -d /tmp/tpm-luks-slot.XXXXXX)
# Under /run, not /tmp: started from the RAUC service, mount_t may not mount
# on the service's temporary directories (initrc_tmp_t)
MNT=/run/securepi-luks-slot
cleanup() {
    umount "$MNT" 2>/dev/null || true
    rmdir "$MNT" 2>/dev/null || true
    rm -rf "$WORKDIR"
    tpm2_flushcontext --transient-object 2>/dev/null || true
}
trap cleanup EXIT

hex_to_bin() {
    printf "$(echo "$1" | sed 's/../\\x&/g')"
}

# PCR_new = SHA-256(PCR_old || digest)
extend() {
    { hex_to_bin "$1"; hex_to_bin "$2"; } | sha256sum | cut -d' ' -f1
}

# PCR 8 after tpm-measure-boot, for a boot.img with the given SHA-256
predict_pcr8() {
    PCR=0000000000000000000000000000000000000000000000000000000000000000
    PCR=$(extend "$PCR" "$1")
    PCR=$(extend "$PCR" "$(sha256sum < "$BL/signed" | cut -d' ' -f1)")
    extend "$PCR" "$(sha256sum < "$BL/version" | cut -d' ' -f1)"
}

# SHA-256 of the boot.img on a slot's boot partition
slot_bootimg_sha256() {
    mkdir -p "$MNT"
    mount -t vfat -o ro,nosuid,nodev,noexec "$(slot_boot_dev "$1")" "$MNT"
    sha256sum "$MNT/boot.img" | cut -d' ' -f1
    umount "$MNT"
}

current_pcr8() {
    tpm2_pcrread "$PCRS" -o "$WORKDIR/pcr.cur" >/dev/null
    od -An -tx1 -v "$WORKDIR/pcr.cur" | tr -d ' \n'
}

seal() {
    TARGET=$1
    CURRENT=$(booted_slot)
    [ "$TARGET" != "$CURRENT" ] ||
        { echo "slot $TARGET is running, its key is already sealed" >&2; exit 1; }

    if [ "$(predict_pcr8 "$(slot_bootimg_sha256 "$CURRENT")")" != "$(current_pcr8)" ]; then
        echo "PCR 8 prediction does not match this boot, not sealing" >&2
        exit 1
    fi
    PREDICTED=$(predict_pcr8 "$(slot_bootimg_sha256 "$TARGET")")
    echo "slot $TARGET: expected PCR 8 $PREDICTED"
    hex_to_bin "$PREDICTED" > "$WORKDIR/pcr.bin"

    tpm2_createprimary -C o -g sha256 -G ecc -c "$WORKDIR/primary.ctx" >/dev/null

    # Unseal with the running slot's copy, as tpm-luks-unlock does
    tpm2_nvread -C o "$(nv_pub "$CURRENT")" > "$WORKDIR/cur.pub"
    tpm2_nvread -C o "$(nv_priv "$CURRENT")" > "$WORKDIR/cur.priv"
    tpm2_load -C "$WORKDIR/primary.ctx" -u "$WORKDIR/cur.pub" -r "$WORKDIR/cur.priv" \
        -c "$WORKDIR/cur.ctx" >/dev/null
    tpm2_startauthsession -S "$WORKDIR/pol.ctx" --policy-session -c "$WORKDIR/primary.ctx"
    tpm2_sessionconfig "$WORKDIR/pol.ctx" --enable-encrypt
    tpm2_policypcr -S "$WORKDIR/pol.ctx" -l "$PCRS" >/dev/null
    tpm2_unseal -c "$WORKDIR/cur.ctx" -p "session:$WORKDIR/pol.ctx" -o "$WORKDIR/key"
    tpm2_flushcontext "$WORKDIR/pol.ctx"

    # Policy for the predicted value instead of the current one (-f)
    tpm2_startauthsession -S "$WORKDIR/trial.ctx"
    tpm2_policypcr -S "$WORKDIR/trial.ctx" -l "$PCRS" -f "$WORKDIR/pcr.bin" \
        -L "$WORKDIR/pcr.policy" >/dev/null
    tpm2_flushcontext "$WORKDIR/trial.ctx"

    # Same object attributes and decrypt session as tpm-luks-provision
    tpm2_startauthsession --hmac-session -S "$WORKDIR/enc.ctx" -c "$WORKDIR/primary.ctx"
    tpm2_sessionconfig "$WORKDIR/enc.ctx" --enable-decrypt
    tpm2_create -C "$WORKDIR/primary.ctx" -P "session:$WORKDIR/enc.ctx" \
        -L "$WORKDIR/pcr.policy" -a "fixedtpm|fixedparent" -i "$WORKDIR/key" \
        -u "$WORKDIR/sealed.pub" -r "$WORKDIR/sealed.priv" >/dev/null
    tpm2_flushcontext "$WORKDIR/enc.ctx"

    drop "$TARGET"
    tpm2_nvdefine -C o -s "$(stat -c %s "$WORKDIR/sealed.pub")" -a "ownerread|ownerwrite" "$(nv_pub "$TARGET")" >/dev/null
    tpm2_nvwrite -C o -i "$WORKDIR/sealed.pub" "$(nv_pub "$TARGET")"
    tpm2_nvdefine -C o -s "$(stat -c %s "$WORKDIR/sealed.priv")" -a "ownerread|ownerwrite" "$(nv_priv "$TARGET")" >/dev/null
    tpm2_nvwrite -C o -i "$WORKDIR/sealed.priv" "$(nv_priv "$TARGET")"
    echo "slot $TARGET: key sealed"
}

drop() {
    for NV in "$(nv_pub "$1")" "$(nv_priv "$1")"; do
        tpm2_nvundefine -C o "$NV" 2>/dev/null || true
    done
}

case "${1:-}" in
    seal) seal "$2" ;;
    drop) drop "$2"; echo "slot $2: key removed" ;;
    *) echo "usage: $0 seal|drop <slot>" >&2; exit 1 ;;
esac
