SUMMARY = "RAUC A/B update integration for the Raspberry Pi 5 firmware"
DESCRIPTION = "RAUC bootloader backend that selects slots through autoboot.txt \
and the firmware tryboot flag, the downgrade and rollback floor checks run \
before an install, the boot health check that must pass before RAUC commits \
a slot, the deadline for a trial boot, and the pull update check."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://rauc-autoboot.sh \
           file://rauc-version-check.sh \
           file://securepi-rollback-floor.sh \
           file://securepi-boot-check.sh \
           file://securepi-boot-check.service \
           file://securepi-trial-timeout.sh \
           file://securepi-trial-timeout.service \
           file://securepi-trial-timeout.timer \
           file://securepi-update-check.sh \
           file://securepi-update-check.service \
           file://securepi-update-check.timer \
           file://update.conf"

inherit systemd

SYSTEMD_SERVICE:${PN} = "securepi-boot-check.service securepi-trial-timeout.timer \
                          securepi-update-check.timer"
SYSTEMD_AUTO_ENABLE:${PN} = "enable"

# raspi-utils: vcmailbox sets the tryboot flag
# rauc-mark-good: commits the slot after boot-complete.target
# tpm-luks-unlock: tpm-luks-slot seals the data partition key per slot
# tpm2-tools: the rollback floor lives in a TPM NV index
# busybox: wget fetches the newest version from the update server
RDEPENDS:${PN} = "rauc rauc-mark-good raspi-utils tpm-luks-unlock tpm2-tools busybox"

do_install() {
    install -d ${D}${libdir}/securepi
    install -m 0750 ${WORKDIR}/rauc-autoboot.sh ${D}${libdir}/securepi/rauc-autoboot
    install -m 0750 ${WORKDIR}/rauc-version-check.sh ${D}${libdir}/securepi/rauc-version-check
    install -m 0750 ${WORKDIR}/securepi-boot-check.sh ${D}${libdir}/securepi/securepi-boot-check
    install -m 0750 ${WORKDIR}/securepi-trial-timeout.sh ${D}${libdir}/securepi/securepi-trial-timeout
    install -m 0750 ${WORKDIR}/securepi-update-check.sh ${D}${libdir}/securepi/securepi-update-check

    install -d ${D}${sysconfdir}/securepi
    install -m 0644 ${WORKDIR}/update.conf ${D}${sysconfdir}/securepi/update.conf

    install -d ${D}${sbindir}
    install -m 0750 ${WORKDIR}/securepi-rollback-floor.sh ${D}${sbindir}/securepi-rollback-floor

    install -d ${D}${systemd_system_unitdir}
    install -m 0644 ${WORKDIR}/securepi-boot-check.service ${D}${systemd_system_unitdir}/
    install -m 0644 ${WORKDIR}/securepi-trial-timeout.service ${D}${systemd_system_unitdir}/
    install -m 0644 ${WORKDIR}/securepi-trial-timeout.timer ${D}${systemd_system_unitdir}/
    install -m 0644 ${WORKDIR}/securepi-update-check.service ${D}${systemd_system_unitdir}/
    install -m 0644 ${WORKDIR}/securepi-update-check.timer ${D}${systemd_system_unitdir}/
}

FILES:${PN} = "${libdir}/securepi/rauc-autoboot \
               ${libdir}/securepi/rauc-version-check \
               ${libdir}/securepi/securepi-boot-check \
               ${libdir}/securepi/securepi-trial-timeout \
               ${libdir}/securepi/securepi-update-check \
               ${sysconfdir}/securepi/update.conf \
               ${sbindir}/securepi-rollback-floor \
               ${systemd_system_unitdir}/securepi-boot-check.service \
               ${systemd_system_unitdir}/securepi-trial-timeout.service \
               ${systemd_system_unitdir}/securepi-trial-timeout.timer \
               ${systemd_system_unitdir}/securepi-update-check.service \
               ${systemd_system_unitdir}/securepi-update-check.timer"
