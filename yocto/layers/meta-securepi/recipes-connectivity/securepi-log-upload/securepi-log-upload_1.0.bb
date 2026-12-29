SUMMARY = "Upload of the journal to a log server over mutual TLS"
DESCRIPTION = "systemd-journal-upload with the device's \
TPM-held client key (securepi-tls-identity). Installed only when \
SECUREPI_LOG_UPLOAD = \"1\"."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://journal-upload-securepi.conf \
           file://log-upload.nft"

inherit allarch

RDEPENDS:${PN} = "systemd-journal-upload securepi-tls-identity tpm-luks-unlock securepi-firewall"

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
    install -d ${D}${systemd_system_unitdir}/systemd-journal-upload.service.d
    install -m 0644 ${WORKDIR}/journal-upload-securepi.conf \
        ${D}${systemd_system_unitdir}/systemd-journal-upload.service.d/securepi.conf

    # The CA the log server's certificate must chain to, and where to upload
    install -d ${D}${sysconfdir}/securepi-log
    install -m 0644 ${SECUREPI_LOG_UPLOAD_CA} ${D}${sysconfdir}/securepi-log/ca.crt
    install -d ${D}${sysconfdir}/systemd/journal-upload.conf.d
    printf '%s\n' "[Upload]" "URL=${SECUREPI_LOG_UPLOAD_URL}" \
        "ServerKeyFile=/run/securepi-tls/key.pem" \
        "ServerCertificateFile=/run/securepi-tls/cert.pem" \
        "TrustedCertificateFile=${sysconfdir}/securepi-log/ca.crt" \
        > ${D}${sysconfdir}/systemd/journal-upload.conf.d/securepi.conf

    install -d ${D}${sysconfdir}/nftables.d
    install -m 0600 ${WORKDIR}/log-upload.nft ${D}${sysconfdir}/nftables.d/log-upload.nft
}

FILES:${PN} = "${sysconfdir} ${systemd_system_unitdir}"
