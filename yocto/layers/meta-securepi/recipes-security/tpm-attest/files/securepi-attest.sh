#!/bin/sh
# Remote attestation with the TPM.
#
# The endorsement key (EK) is derived from the TPM's endorsement seed with the
# standard ECC template, so it matches the manufacturer EK certificate in NV.
# The attestation key (AK) is a restricted signing key created under the EK:
# the TPM only lets it sign data the TPM produced itself, such as a quote.
# Both are kept at the TCG reference handles, so they stay the same across
# reboots and re-flashes and a verifier can enroll the AK public key once.
#
# Enrollment proves the AK lives in a genuine TPM: the verifier checks the
# EK certificate against the TPM vendor CA, then encrypts a secret to the EK
# that only this TPM can recover, and only for this AK (credential
# activation).
#
# A quote is the TPM's signature over the current PCR values and a nonce
# chosen by the verifier. The nonce makes every quote fresh, so a recorded
# quote cannot be replayed.
#
# bind ties the OP-TEE device identity key to a quote: the quote's
# qualifying data is SHA-256 over the nonce and that key's public PEM, and
# the identity key signs the same data to show it is held on this device.
set -eu

EK_HANDLE=0x81010001
# TCG index of the manufacturer certificate for the ECC P-256 EK
EK_CERT_INDEX=0x01C0000A
AK_HANDLE=0x81010002
PCRS=sha256:8

usage() {
    cat >&2 <<EOF
usage: securepi-attest provision
       securepi-attest pubkey
       securepi-attest enroll <output-dir>
       securepi-attest activate <credential-blob> <secret-out>
       securepi-attest quote <nonce-hex> <output-dir>
       securepi-attest bind <nonce-hex> <output-dir>
EOF
    exit 2
}

have() {
    tpm2_readpublic -Q -c "$1" >/dev/null 2>&1
}

provision() {
    if ! have "$EK_HANDLE"; then
        tpm2_createek -Q -G ecc -c "$EK_HANDLE"
        echo "Persisted the endorsement key at $EK_HANDLE"
    fi
    if ! have "$AK_HANDLE"; then
        tmp=$(mktemp -d)
        trap 'rm -rf "$tmp"' EXIT
        tpm2_createak -Q -C "$EK_HANDLE" -c "$tmp/ak.ctx" \
            -G ecc -g sha256 -s ecdsa
        tpm2_evictcontrol -Q -C o -c "$tmp/ak.ctx" "$AK_HANDLE"
        echo "Persisted the attestation key at $AK_HANDLE"
    fi
}

pubkey() {
    tmp=$(mktemp -d)
    trap 'rm -rf "$tmp"' EXIT
    tpm2_readpublic -Q -c "$AK_HANDLE" -f pem -o "$tmp/ak.pem"
    cat "$tmp/ak.pem"
}

enroll() {
    mkdir -p "$1"
    tpm2_nvread -Q "$EK_CERT_INDEX" -o "$1/ek-cert.der"
    tpm2_readpublic -Q -c "$EK_HANDLE" -f pem -o "$1/ek.pem"
    # TPM2B_PUBLIC: the verifier reads the attributes and computes the name
    tpm2_readpublic -Q -c "$AK_HANDLE" -o "$1/ak.pub"
    tpm2_readpublic -Q -c "$AK_HANDLE" -f pem -o "$1/ak.pem"
}

activate() {
    tmp=$(mktemp -d)
    trap 'tpm2_flushcontext "$tmp/session.ctx" 2>/dev/null; rm -rf "$tmp"' EXIT
    # The EK may only be used with endorsement hierarchy authorization
    tpm2_startauthsession -Q --policy-session -S "$tmp/session.ctx"
    tpm2_policysecret -Q -S "$tmp/session.ctx" -c e
    tpm2_activatecredential -Q -c "$AK_HANDLE" -C "$EK_HANDLE" -i "$1" \
        -o "$2" -P "session:$tmp/session.ctx"
}

check_nonce() {
    # Up to 32 bytes of qualifying data, given as lowercase hex
    echo "$1" | grep -Eq '^([0-9a-f]{2}){8,32}$' ||
        { echo "nonce must be 8 to 32 bytes of lowercase hex" >&2; exit 2; }
}

quote() {
    mkdir -p "$2"
    tpm2_quote -Q -c "$AK_HANDLE" -l "$PCRS" -q "$1" -g sha256 \
        -m "$2/quote.msg" -s "$2/quote.sig" -o "$2/quote.pcrs"
}

bind() {
    mkdir -p "$2"
    securepi-keystore pubkey > "$2/identity.pem"
    { printf '%s\n' "$1"; cat "$2/identity.pem"; } > "$2/binding.txt"
    openssl dgst -sha256 -binary "$2/binding.txt" |
        securepi-keystore sign > "$2/identity.sig"
    quote "$(openssl dgst -sha256 -r "$2/binding.txt" | cut -c1-64)" "$2"
}

case "${1:-}" in
    provision) [ $# -eq 1 ] || usage; provision ;;
    pubkey)    [ $# -eq 1 ] || usage; pubkey ;;
    enroll)    [ $# -eq 2 ] || usage; enroll "$2" ;;
    activate)  [ $# -eq 3 ] || usage; activate "$2" "$3" ;;
    quote)     [ $# -eq 3 ] || usage; check_nonce "$2"; quote "$2" "$3" ;;
    bind)      [ $# -eq 3 ] || usage; check_nonce "$2"; bind "$2" "$3" ;;
    *)         usage ;;
esac
