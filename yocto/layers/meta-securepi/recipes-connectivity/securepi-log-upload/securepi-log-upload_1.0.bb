SUMMARY = "Upload of the journal to a log server over mutual TLS"
DESCRIPTION = "systemd-journal-upload with a client key that is created \
inside the TPM and never leaves it. The key and its certificate are kept in \
TPM NV memory, so the device is enrolled once. Installed only when \
SECUREPI_LOG_UPLOAD = \"1\"."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://openssl-tpm2.cnf \
           file://securepi-log-identity \
           file://securepi-log-identity.service \
           file://journal-upload-securepi.conf \
           file://log-upload.nft"

inherit allarch systemd

SYSTEMD_SERVICE:${PN} = "securepi-log-identity.service"
SYSTEMD_AUTO_ENABLE:${PN} = "enable"

RDEPENDS:${PN} = "systemd-journal-upload tpm2-openssl openssl-bin tpm2-tools \
                  libtss2-tcti-device tpm-luks-unlock securepi-firewall"

python () {
    for var in ('SECUREPI_LOG_UPLOAD_URL', 'SECUREPI_LOG_UPLOAD_CA'):
        if not d.getVar(var):
            raise bb.parse.SkipRecipe("%s is not set" % var)
    if not os.path.isfile(d.getVar('SECUREPI_LOG_UPLOAD_CA')):
        bb.fatal("SECUREPI_LOG_UPLOAD_CA: %s does not exist" % d.getVar('SECUREPI_LOG_UPLOAD_CA'))
}

# Rebuild when the CA certificate changes, it is outside the layer
do_install[file-checksums] += "${SECUREPI_LOG_UPLOAD_CA}:True"

do_install() {
    install -d ${D}${sysconfdir}/ssl
    install -m 0644 ${WORKDIR}/openssl-tpm2.cnf ${D}${sysconfdir}/ssl/openssl-tpm2.cnf

    install -d ${D}${sbindir}
    install -m 0750 ${WORKDIR}/securepi-log-identity ${D}${sbindir}/securepi-log-identity

    install -d ${D}${systemd_system_unitdir}/systemd-journal-upload.service.d
    install -m 0644 ${WORKDIR}/securepi-log-identity.service ${D}${systemd_system_unitdir}/
    install -m 0644 ${WORKDIR}/journal-upload-securepi.conf \
        ${D}${systemd_system_unitdir}/systemd-journal-upload.service.d/securepi.conf

    # The CA the log server's certificate must chain to, and where to upload
    install -d ${D}${sysconfdir}/securepi-log
    install -m 0644 ${SECUREPI_LOG_UPLOAD_CA} ${D}${sysconfdir}/securepi-log/ca.crt
    install -d ${D}${sysconfdir}/systemd/journal-upload.conf.d
    printf '%s\n' "[Upload]" "URL=${SECUREPI_LOG_UPLOAD_URL}" \
        "ServerKeyFile=/run/securepi-log/key.pem" \
        "ServerCertificateFile=/run/securepi-log/cert.pem" \
        "TrustedCertificateFile=${sysconfdir}/securepi-log/ca.crt" \
        > ${D}${sysconfdir}/systemd/journal-upload.conf.d/securepi.conf

    install -d ${D}${sysconfdir}/nftables.d
    install -m 0600 ${WORKDIR}/log-upload.nft ${D}${sysconfdir}/nftables.d/log-upload.nft
}

FILES:${PN} = "${sysconfdir} ${sbindir} ${systemd_system_unitdir}"
