SUMMARY = "TLS client identity held in the TPM"
DESCRIPTION = "An ECDSA P-256 key created inside the TPM, which never leaves \
it, and the certificate a CA issued for it. Both are kept in TPM NV memory, so \
the device is enrolled once. The key file OpenSSL loads through the tpm2 \
provider is written to /run/securepi-tls at boot, for services in the group \
securepi-tls."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://openssl-tpm2.cnf \
           file://securepi-tls-identity \
           file://securepi-tls-identity.service"

S = "${WORKDIR}"

inherit allarch systemd useradd

USERADD_PACKAGES = "${PN}"
GROUPADD_PARAM:${PN} = "--system securepi-tls"

SYSTEMD_SERVICE:${PN} = "securepi-tls-identity.service"
SYSTEMD_AUTO_ENABLE:${PN} = "enable"

# policycoreutils-setfiles: restorecon labels the files in /run
RDEPENDS:${PN} = "tpm2-openssl openssl-bin tpm2-tools libtss2-tcti-device \
                  policycoreutils-setfiles tpm-attest"

do_install() {
    install -d ${D}${sysconfdir}/ssl
    install -m 0644 ${WORKDIR}/openssl-tpm2.cnf ${D}${sysconfdir}/ssl/openssl-tpm2.cnf

    install -d ${D}${sbindir}
    install -m 0750 ${WORKDIR}/securepi-tls-identity ${D}${sbindir}/securepi-tls-identity

    install -d ${D}${systemd_system_unitdir}
    install -m 0644 ${WORKDIR}/securepi-tls-identity.service ${D}${systemd_system_unitdir}/
}

FILES:${PN} = "${sysconfdir} ${sbindir} ${systemd_system_unitdir}"
