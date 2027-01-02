# Binds the LUKS key to this board. Sourced by tpm-luks-unlock and
# tpm-luks-provision.
#
# PCR 8 can be computed from the files on the SD card, and the TPM is a module
# on the GPIO header: plugged into another computer it releases its key to
# anyone who extends the right values. The LUKS passphrase is therefore not the
# TPM's key itself but HMAC-SHA256(device secret, TPM key). The device secret
# is the 256-bit device unique private key in the OTP fuses of the SoC, which
# only software started from our signed boot.img can read.
#
# The secret never appears in the arguments of a process, which every user can
# see in /proc: printf is a shell builtin.

# The secret as 64 hex digits. Fails if it was never written (all zero).
device_secret() {
    # Get 8 OTP rows from offset 0. The reply has the values in fields 8 to 15
    vcmailbox 0x00030081 40 40 0 8 0 0 0 0 0 0 0 0 2>/dev/null |
        awk '{ for (i = 8; i <= 15; i++) { v = $i; sub(/^0x/, "", v); s = s v } }
             END { if (length(s) != 64 || s ~ /^0*$/) exit 1; print s }'
}

hex_to_bin() {
    printf "$(echo "$1" | sed 's/../\\x&/g')"
}

# The 64-byte HMAC key block of the secret $1, XORed with the byte $2
hmac_pad() {
    KEY=$1
    KEY=${KEY}0000000000000000000000000000000000000000000000000000000000000000
    OUT=
    while [ -n "$KEY" ]; do
        REST=${KEY#??}
        OUT=$OUT$(printf '%02x' $((0x${KEY%"$REST"} ^ $2)))
        KEY=$REST
    done
    hex_to_bin "$OUT"
}

# HMAC-SHA256 with the secret $1 over stdin, as 32 raw bytes
device_hmac() {
    INNER=$( { hmac_pad "$1" 0x36; cat; } | sha256sum | cut -d' ' -f1)
    hex_to_bin "$( { hmac_pad "$1" 0x5c; hex_to_bin "$INNER"; } | sha256sum | cut -d' ' -f1)"
}

# LUKS passphrase for the TPM's key in the file $1, written to the file $2.
# Fails if the board has no device secret.
bind_to_device() {
    SECRET=$(device_secret) || return 1
    { printf 'securepi-luks-v1'; cat "$1"; } | device_hmac "$SECRET" > "$2"
    SECRET=
    [ "$(wc -c < "$2")" -eq 32 ]
}

# Keyslots of the LUKS volume $1 in use
luks_keyslots() {
    cryptsetup luksDump "$1" | sed -n '/^Keyslots:/,/^[A-Z]/s/^  \([0-9]*\): luks2.*/\1/p'
}

# Remove every keyslot of the volume $1 except the one the passphrase in the
# file $2 opens, so that the TPM's key alone no longer opens it
retire_unbound_keys() {
    [ "$(luks_keyslots "$1" | wc -l)" -gt 1 ] || return 0
    KEEP=$(cat "$2" | cryptsetup open --test-passphrase -v --key-file=- "$1" |
        sed -n 's/^Key slot \([0-9]*\) unlocked.*/\1/p')
    [ -n "$KEEP" ] || return 1
    for N in $(luks_keyslots "$1"); do
        if [ "$N" != "$KEEP" ]; then
            cat "$2" | cryptsetup luksKillSlot --batch-mode --key-file=- "$1" "$N"
            echo "removed keyslot $N, it was not bound to this board"
        fi
    done
}
