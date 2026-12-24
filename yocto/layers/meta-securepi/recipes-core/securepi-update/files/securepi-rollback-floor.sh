#!/bin/sh
# Rollback floor: the lowest security version this device still accepts.
#
#   securepi-rollback-floor get     print the floor (0 when never raised)
#   securepi-rollback-floor raise   raise it to the running release's version
#
# Every release carries a security version, a small integer raised only when
# a release fixes a security problem (SECUREPI_SECURITY_VERSION). The floor is
# kept in a TPM NV bit field: version N sets bit N-1, and the floor is the
# highest bit set. The TPM only lets bits be set, never cleared, so the floor
# cannot go down by writing to the index, and re-flashing the SD card does not
# touch it.
set -eu

export TPM2TOOLS_TCTI="device:/dev/tpmrm0"
NV=0x01500020

floor() {
    # An index that does not exist or was never written counts as 0
    V=$(tpm2_nvread -C o -s 8 "$NV" 2>/dev/null | od -An -tu8 --endian=big | tr -d ' ')
    V=${V:-0}
    N=0
    while [ "$V" -ne 0 ]; do
        V=$((V >> 1))
        N=$((N + 1))
    done
    echo "$N"
}

running() {
    sed -n 's/^SECUREPI_SECURITY_VERSION=//p' /etc/os-release | tr -d '"'
}

case "${1:-}" in
    get)
        floor
        ;;
    raise)
        N=$(running)
        # Bit 63 would not fit the shell's signed 64-bit arithmetic
        echo "$N" | grep -Eq '^[0-9]+$' && [ "$N" -ge 1 ] && [ "$N" -le 63 ] ||
            { echo "invalid security version '$N'" >&2; exit 1; }
        [ "$(floor)" -lt "$N" ] || exit 0
        tpm2_nvreadpublic "$NV" >/dev/null 2>&1 ||
            tpm2_nvdefine -C o -s 8 -a "nt=bits|ownerread|ownerwrite" "$NV" >/dev/null
        tpm2_nvsetbits -C o -i "$(printf '0x%x' $((1 << (N - 1))))" "$NV"
        echo "rollback floor raised to $N"
        ;;
    *)
        echo "usage: $0 get|raise" >&2
        exit 1
        ;;
esac
