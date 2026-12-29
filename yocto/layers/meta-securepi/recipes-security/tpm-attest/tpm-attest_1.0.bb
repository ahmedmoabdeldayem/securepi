SUMMARY = "TPM attestation key and PCR quotes for remote attestation"
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://securepi-attest.sh \
           file://tpm-attest-provision.service"

inherit systemd

SYSTEMD_SERVICE:${PN} = "tpm-attest-provision.service"
SYSTEMD_AUTO_ENABLE:${PN} = "enable"

# securepi-keystore and openssl-bin: bind
RDEPENDS:${PN} = "tpm2-tools tpm-measure-boot securepi-keystore openssl-bin"

do_install() {
    install -d ${D}${bindir}
    # Holds no secret: access to the TPM device decides who can use it
    install -m 0755 ${WORKDIR}/securepi-attest.sh ${D}${bindir}/securepi-attest

    install -d ${D}${systemd_system_unitdir}
    install -m 0644 ${WORKDIR}/tpm-attest-provision.service ${D}${systemd_system_unitdir}/
}

FILES:${PN} = "${bindir}/securepi-attest \
               ${systemd_system_unitdir}/tpm-attest-provision.service"
