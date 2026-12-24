FILESEXTRAPATHS:prepend := "${THISDIR}/files:"

SRC_URI:append = " file://securepi-fit-signature.cfg file://securepi-boot.cfg"

# Embed the FIT signing public key into U-Boot's device tree at build time.
# U-Boot uses this to verify the FIT image signature on every boot.
UBOOT_SIGN_ENABLE = "1"
UBOOT_SIGN_KEYDIR = "${TOPDIR}/../keys/fit-signing"
UBOOT_SIGN_KEYNAME = "securepi-fit-key"

# Fail the build if an option from the fragments did not make it into the
# final .config (renamed symbols and unmet dependencies are dropped silently)
do_configure:append() {
    MISSING=""
    for FRAG in ${WORKDIR}/securepi-fit-signature.cfg ${WORKDIR}/securepi-boot.cfg; do
        while read -r LINE; do
            case "$LINE" in
                CONFIG_*=n)
                    grep -q "^${LINE%%=*}=" "${B}/.config" && MISSING="$MISSING ${LINE%%=*}"
                    ;;
                CONFIG_*=*)
                    grep -qxF "$LINE" "${B}/.config" || MISSING="$MISSING ${LINE%%=*}"
                    ;;
            esac
        done < "$FRAG"
    done
    for SYM in $MISSING; do
        bberror "$SYM: .config has $(grep -E "^${SYM}=|^# ${SYM} is not set" ${B}/.config || echo '(absent)')"
    done
    [ -z "$MISSING" ] || bbfatal "U-Boot fragment options not applied: see errors above"
}
