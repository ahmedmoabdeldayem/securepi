# Shared by tpm-luks-unlock, tpm-luks-provision and tpm-luks-slot.
#
# Each A/B slot has its own sealed copy of the LUKS key in TPM NVRAM, sealed
# to the PCR 8 value that slot's boot.img produces. Slot A keeps the indices
# used before the A/B layout, so an existing provisioning stays valid.

export TPM2TOOLS_TCTI="device:/dev/tpmrm0"

PCRS=sha256:8
BL=/proc/device-tree/chosen/bootloader

# NV index of the public and the private part of a slot's sealed key
nv_pub() {
    case "$1" in
        A) echo 0x01500010 ;;
        B) echo 0x01500012 ;;
        *) echo "unknown slot $1" >&2; return 1 ;;
    esac
}

nv_priv() {
    case "$1" in
        A) echo 0x01500011 ;;
        B) echo 0x01500013 ;;
        *) echo "unknown slot $1" >&2; return 1 ;;
    esac
}

# Slot the firmware booted, from the boot partition it reports
booted_slot() {
    case "$(od -An -tu4 --endian=big "$BL/partition" | tr -d ' ')" in
        2) echo A ;;
        3) echo B ;;
        *) echo "unknown boot partition" >&2; return 1 ;;
    esac
}

# Boot partition of a slot
slot_boot_dev() {
    case "$1" in
        A) echo /dev/mmcblk0p2 ;;
        B) echo /dev/mmcblk0p3 ;;
        *) echo "unknown slot $1" >&2; return 1 ;;
    esac
}
