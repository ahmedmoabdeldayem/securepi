SUMMARY = "Persistent journal on the encrypted data partition"
DESCRIPTION = "Keeps the systemd journal across reboots on the LUKS data \
partition, with a size limit and Forward Secure Sealing, and makes it the \
only log: syslog messages go straight into the journal."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://10-securepi.conf \
           file://securepi-journal-setup \
           file://securepi-journal.service"

inherit systemd allarch

SYSTEMD_SERVICE:${PN} = "securepi-journal.service"
SYSTEMD_AUTO_ENABLE:${PN} = "enable"

# coreutils: cp --sparse
RDEPENDS:${PN} = "tpm-luks-unlock coreutils"

do_install() {
    install -d ${D}${nonarch_libdir}/systemd/journald.conf.d
    install -m 0644 ${WORKDIR}/10-securepi.conf ${D}${nonarch_libdir}/systemd/journald.conf.d/

    install -d ${D}${libexecdir}
    install -m 0755 ${WORKDIR}/securepi-journal-setup ${D}${libexecdir}/

    install -d ${D}${systemd_system_unitdir}
    install -m 0644 ${WORKDIR}/securepi-journal.service ${D}${systemd_system_unitdir}/
}

FILES:${PN} = "${nonarch_libdir}/systemd/journald.conf.d ${libexecdir} ${systemd_system_unitdir}"
