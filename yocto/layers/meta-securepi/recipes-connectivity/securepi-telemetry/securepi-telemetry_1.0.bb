SUMMARY = "Health reports signed by the TPM"
DESCRIPTION = "Every 10 minutes sends the state of the device (version, \
failed units, SELinux, firewall, data partition) over mutual TLS. The TPM \
attestation key signs PCR 8 together with a hash of the report and a nonce of \
the receiver. Runs as its own user in its own SELinux domain. Installed only \
when SECUREPI_TELEMETRY = \"1\"."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://securepi-telemetry \
           file://securepi-telemetry.service \
           file://securepi-telemetry.timer \
           file://telemetry.nft"

S = "${WORKDIR}"

inherit allarch systemd useradd

USERADD_PACKAGES = "${PN}"
USERADD_PARAM:${PN} = "--system --user-group --no-create-home \
    --home-dir /nonexistent --shell /sbin/nologin securepi-telemetry"

SYSTEMD_SERVICE:${PN} = "securepi-telemetry.timer"
SYSTEMD_AUTO_ENABLE:${PN} = "enable"

RDEPENDS:${PN} = "curl coreutils securepi-tls-identity tpm-attest securepi-firewall"

python () {
    import re
    url, ca = d.getVar('SECUREPI_TELEMETRY_URL'), d.getVar('SECUREPI_TELEMETRY_CA')
    if not url or not ca:
        raise bb.parse.SkipRecipe("SECUREPI_TELEMETRY_URL or SECUREPI_TELEMETRY_CA is not set")
    # The firewall rule allows this port only
    if not re.fullmatch(r'https://[^/:\s]+:8443', url):
        bb.fatal("SECUREPI_TELEMETRY_URL must look like https://host:8443")
    if not os.path.isfile(ca):
        bb.fatal("SECUREPI_TELEMETRY_CA: %s does not exist" % ca)
}

# Rebuild when the CA certificate changes, it is outside the layer
do_install[file-checksums] += "${SECUREPI_TELEMETRY_CA}:True"

do_install() {
    install -d ${D}${libdir}/securepi
    install -m 0755 ${WORKDIR}/securepi-telemetry ${D}${libdir}/securepi/securepi-telemetry

    install -d ${D}${systemd_system_unitdir}
    install -m 0644 ${WORKDIR}/securepi-telemetry.service \
        ${WORKDIR}/securepi-telemetry.timer ${D}${systemd_system_unitdir}/

    install -d ${D}${sysconfdir}/securepi-telemetry ${D}${sysconfdir}/nftables.d
    install -m 0644 ${SECUREPI_TELEMETRY_CA} ${D}${sysconfdir}/securepi-telemetry/ca.crt
    echo "TELEMETRY_URL=${SECUREPI_TELEMETRY_URL}" > ${D}${sysconfdir}/securepi-telemetry/telemetry.conf
    install -m 0600 ${WORKDIR}/telemetry.nft ${D}${sysconfdir}/nftables.d/telemetry.nft
}

FILES:${PN} = "${sysconfdir} ${libdir}/securepi ${systemd_system_unitdir}"
