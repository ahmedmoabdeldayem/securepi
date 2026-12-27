SUMMARY = "Upload of the journal to a log server over mutual TLS"
DESCRIPTION = "systemd-journal-upload with a client key that is created \
inside the TPM and never leaves it. Installed only when \
SECUREPI_LOG_UPLOAD = \"1\"."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://openssl-tpm2.cnf"

inherit allarch

RDEPENDS:${PN} = "systemd-journal-upload tpm2-openssl openssl-bin libtss2-tcti-device"

do_install() {
    install -d ${D}${sysconfdir}/ssl
    install -m 0644 ${WORKDIR}/openssl-tpm2.cnf ${D}${sysconfdir}/ssl/openssl-tpm2.cnf
}

FILES:${PN} = "${sysconfdir}/ssl/openssl-tpm2.cnf"
