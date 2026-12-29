SUMMARY = "Push alerts for signs of an attack found in the journal"
DESCRIPTION = "Every 5 minutes reads the new journal entries and sends one \
summary of failed SSH logins, SELinux denials, failed services, failed \
updates and a full or missing data partition to an HTTPS URL, such as an \
ntfy.sh topic, and optionally calls a heartbeat URL after each run. Runs as its own user in its own SELinux domain. Installed only \
when SECUREPI_ALERT = \"1\"."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://securepi-alert \
           file://securepi-alert.service \
           file://securepi-alert.timer \
           file://alert.nft"

S = "${WORKDIR}"

inherit allarch systemd useradd

USERADD_PACKAGES = "${PN}"
USERADD_PARAM:${PN} = "--system --user-group --no-create-home \
    --home-dir /nonexistent --shell /sbin/nologin securepi-alert"

SYSTEMD_SERVICE:${PN} = "securepi-alert.timer"
SYSTEMD_AUTO_ENABLE:${PN} = "enable"

# curl, not busybox wget: wget's TLS does not verify the server certificate
RDEPENDS:${PN} = "curl ca-certificates securepi-firewall"

python () {
    for var in ('SECUREPI_ALERT_URL', 'SECUREPI_HEARTBEAT_URL'):
        url = d.getVar(var)
        if url and not url.startswith('https://'):
            bb.fatal("%s must be an https:// URL" % var)
}

do_install() {
    install -d ${D}${libdir}/securepi
    install -m 0755 ${WORKDIR}/securepi-alert ${D}${libdir}/securepi/securepi-alert

    install -d ${D}${systemd_system_unitdir}
    install -m 0644 ${WORKDIR}/securepi-alert.service ${WORKDIR}/securepi-alert.timer \
        ${D}${systemd_system_unitdir}/

    install -d ${D}${sysconfdir}/nftables.d
    install -m 0600 ${WORKDIR}/alert.nft ${D}${sysconfdir}/nftables.d/alert.nft

    # The URLs may carry a secret (an ntfy topic, a ping key): readable by the
    # service only. Without them the URLs come from elsewhere, see the unit's
    # EnvironmentFile.
    if [ -n "${SECUREPI_ALERT_URL}${SECUREPI_HEARTBEAT_URL}" ]; then
        install -d ${D}${sysconfdir}/securepi
        : > ${D}${sysconfdir}/securepi/alert.conf
        [ -z "${SECUREPI_ALERT_URL}" ] ||
            printf 'ALERT_URL=%s\n' "${SECUREPI_ALERT_URL}" >> ${D}${sysconfdir}/securepi/alert.conf
        [ -z "${SECUREPI_HEARTBEAT_URL}" ] ||
            printf 'HEARTBEAT_URL=%s\n' "${SECUREPI_HEARTBEAT_URL}" >> ${D}${sysconfdir}/securepi/alert.conf
        chown root:securepi-alert ${D}${sysconfdir}/securepi/alert.conf
        chmod 0640 ${D}${sysconfdir}/securepi/alert.conf
    fi
}

FILES:${PN} = "${sysconfdir} ${libdir}/securepi ${systemd_system_unitdir}"
