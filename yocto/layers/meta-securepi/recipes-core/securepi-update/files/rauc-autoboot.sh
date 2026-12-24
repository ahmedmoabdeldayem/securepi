#!/bin/sh
# RAUC custom bootloader backend for the Raspberry Pi 5 firmware A/B boot.
#
# autoboot.txt on the first partition holds the committed slot in [all] and
# the candidate in [tryboot]. A tryboot reboot boots the candidate once; the
# next normal reboot is back on the committed slot unless the candidate was
# committed in between. [all] only ever points at a slot that booted fine.
#
# The LUKS key of the data partition is sealed per slot (tpm-luks-slot). A
# slot gets its copy before it is armed for tryboot, and the old slot loses its
# copy once the new one is committed, so going back to the old software no
# longer opens the data partition.
#
# A good boot also raises the rollback floor in the TPM to the running
# release's security version (securepi-rollback-floor).
#
# Slot A boots from partition 2, slot B from partition 3. Both partition
# numbers are single digits, so the file always has the same size and a
# rewrite overwrites one sector in place.
set -eu

AUTOBOOT_DEV=/dev/mmcblk0p1
MNT=/run/securepi-autoboot
BL=/proc/device-tree/chosen/bootloader
# Mailbox tag that sets the firmware's tryboot flag for the next reboot
TAG_SET_REBOOT_FLAGS=0x00038064

part_of() {
    case "$1" in
        A) echo 2 ;;
        B) echo 3 ;;
        *) echo "unknown slot $1" >&2; exit 1 ;;
    esac
}

name_of() {
    case "$1" in
        2) echo A ;;
        3) echo B ;;
        *) echo "unknown boot partition $1" >&2; exit 1 ;;
    esac
}

booted_part() {
    od -An -tu4 --endian=big "$BL/partition" | tr -d ' '
}

mount_autoboot() {
    mkdir -p "$MNT"
    mount -t vfat -o "$1,nosuid,nodev,noexec" "$AUTOBOOT_DEV" "$MNT"
    trap 'umount "$MNT"' EXIT
}

# Partition number in the given autoboot.txt section ("all" or "tryboot")
section_part() {
    sed -n "/^\[$1\]/,/^\[/s/^boot_partition=//p" "$MNT/autoboot.txt" | head -n 1
}

write_autoboot() {
    printf '%s\n' "[all]" "tryboot_a_b=1" "boot_partition=$1" \
        "[tryboot]" "boot_partition=$2" |
        dd of="$MNT/autoboot.txt" conv=notrunc,fsync status=none
    sync
}

case "${1:-}" in
    get-primary)
        mount_autoboot ro
        name_of "$(section_part all)"
        ;;
    get-current)
        name_of "$(booted_part)"
        ;;
    get-state)
        # Only the committed slot is good; a candidate becomes good when it
        # is committed after a successful tryboot
        mount_autoboot ro
        if [ "$(part_of "$2")" = "$(section_part all)" ]; then
            echo good
        else
            echo bad
        fi
        ;;
    set-primary)
        # Make the slot the candidate for the next reboot. The committed slot
        # stays in [all], so a failed boot falls back to it.
        PART=$(part_of "$2")
        mount_autoboot rw
        COMMITTED=$(section_part all)
        [ "$PART" != "$COMMITTED" ] || exit 0
        # Without a key for its PCR 8 the slot could not open the data
        # partition and would fail its boot check, so it is not armed
        tpm-luks-slot seal "$2"
        write_autoboot "$COMMITTED" "$PART"
        vcmailbox "$TAG_SET_REBOOT_FLAGS" 4 0 1 >/dev/null
        ;;
    set-state)
        PART=$(part_of "$2")
        mount_autoboot rw
        COMMITTED=$(section_part all)
        case "$3" in
            good)
                # Only the slot this boot came from has proven that it works
                [ "$PART" = "$(booted_part)" ] ||
                    { echo "slot $2 is not booted, not marking it good" >&2; exit 1; }
                if [ "$PART" != "$COMMITTED" ]; then
                    # Commit it. The old slot becomes the next candidate.
                    write_autoboot "$PART" "$COMMITTED"
                    tpm-luks-slot drop "$(name_of "$COMMITTED")"
                fi
                # Runs on every good boot, so a freshly flashed device gets
                # its floor too, not only an updated one
                securepi-rollback-floor raise
                ;;
            bad)
                [ "$PART" != "$COMMITTED" ] ||
                    { echo "slot $2 is committed, refusing to mark it bad" >&2; exit 1; }
                ;;
            *)
                echo "unknown state $3" >&2; exit 1
                ;;
        esac
        ;;
    *)
        echo "usage: $0 get-primary|get-current|get-state <slot>|set-primary <slot>|set-state <slot> good|bad" >&2
        exit 1
        ;;
esac
