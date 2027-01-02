SUMMARY = "TPM2-backed LUKS auto-unlock service for securedata partition"
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://tpm-luks-common.sh \
           file://device-secret.sh \
           file://tpm-luks-unlock.sh \
           file://tpm-luks-unlock.service \
           file://tpm-luks-provision.sh \
           file://tpm-luks-slot.sh"

inherit systemd

SYSTEMD_SERVICE:${PN} = "tpm-luks-unlock.service"
SYSTEMD_AUTO_ENABLE:${PN} = "enable"

# raspi-utils: vcmailbox reads the device secret
RDEPENDS:${PN} = "raspi-utils tpm2-tools cryptsetup e2fsprogs-mke2fs tpm-measure-boot"

do_install() {
    install -d ${D}${libdir}/securepi
    install -m 0640 ${WORKDIR}/tpm-luks-common.sh ${D}${libdir}/securepi/
    install -m 0640 ${WORKDIR}/device-secret.sh ${D}${libdir}/securepi/
    install -m 0750 ${WORKDIR}/tpm-luks-unlock.sh ${D}${libdir}/securepi/
    install -d ${D}${sbindir}
    install -m 0750 ${WORKDIR}/tpm-luks-provision.sh ${D}${sbindir}/tpm-luks-provision
    install -m 0750 ${WORKDIR}/tpm-luks-slot.sh ${D}${sbindir}/tpm-luks-slot

    install -d ${D}${systemd_system_unitdir}
    install -m 0644 ${WORKDIR}/tpm-luks-unlock.service ${D}${systemd_system_unitdir}/
}

FILES:${PN} = "${libdir}/securepi/tpm-luks-common.sh \
               ${libdir}/securepi/device-secret.sh \
               ${libdir}/securepi/tpm-luks-unlock.sh \
               ${sbindir}/tpm-luks-provision \
               ${sbindir}/tpm-luks-slot \
               ${systemd_system_unitdir}/tpm-luks-unlock.service"
