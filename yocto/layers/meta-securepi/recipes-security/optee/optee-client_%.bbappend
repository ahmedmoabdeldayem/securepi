# tee-supplicant serves the secure world from Linux (loads TA files, stores
# secure storage blobs). meta-arm only ships the template unit: enable the
# instance for the privileged device the OP-TEE driver creates.
SYSTEMD_SERVICE:${PN} = "tee-supplicant@teepriv0.service"
# systemd.bbclass packages the instance name only, so ship the template too
FILES:${PN} += "${systemd_system_unitdir}/tee-supplicant@.service"

# systemd only: without this the SysV script is turned into a second
# tee-supplicant.service, which fails because teepriv0 is already in use
INHIBIT_UPDATERCD_BBCLASS = "1"
do_install:append() {
    rm -f ${D}${sysconfdir}/init.d/tee-supplicant
    rmdir --ignore-fail-on-non-empty ${D}${sysconfdir}/init.d ${D}${sysconfdir}
}
