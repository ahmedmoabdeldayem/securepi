# Replace the upstream D-Bus policy, which lets every local user control RAUC
FILESEXTRAPATHS:prepend := "${THISDIR}/files:"
SRC_URI:append:class-target = " file://de.pengutronix.rauc.conf"

do_install:append:class-target() {
    POLICY="${D}${datadir}/dbus-1/system.d/de.pengutronix.rauc.conf"
    [ -f "$POLICY" ] || bbfatal "RAUC no longer installs $POLICY, check where its D-Bus policy went"
    install -m 0644 ${WORKDIR}/de.pengutronix.rauc.conf "$POLICY"
}
