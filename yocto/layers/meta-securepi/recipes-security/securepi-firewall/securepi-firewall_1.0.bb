SUMMARY = "Deny-by-default nftables firewall"
DESCRIPTION = "nftables ruleset that drops all incoming connections and only \
lets named systemd services open outgoing ones: DHCP, DNS, time sync and the \
updater. Name lookups are limited to the services that need them. Other \
layers add rules and services through /etc/nftables.d."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://nftables.conf \
           file://securepi-firewall.service \
           file://systemd-networkd-firewall.conf \
           file://systemd-resolved-firewall.conf \
           file://systemd-timesyncd-firewall.conf \
           file://rauc-firewall.conf \
           file://securepi-update-check-firewall.conf \
           file://resolved-no-fallback.conf"

inherit systemd

SYSTEMD_SERVICE:${PN} = "securepi-firewall.service"
SYSTEMD_AUTO_ENABLE:${PN} = "enable"

# The kernel builds nftables as modules: the ruleset needs the inet tables,
# conntrack, cgroup socket matching, rate limits and drop logging
RDEPENDS:${PN} = "nftables"
RRECOMMENDS:${PN} = "kernel-module-nf-tables kernel-module-nft-ct \
                     kernel-module-nft-socket kernel-module-nft-limit \
                     kernel-module-nft-log kernel-module-nf-log-syslog"

do_install() {
    install -d ${D}${sysconfdir}/nftables.d
    install -m 0600 ${WORKDIR}/nftables.conf ${D}${sysconfdir}/nftables.conf

    install -d ${D}${sysconfdir}/systemd/resolved.conf.d
    install -m 0644 ${WORKDIR}/resolved-no-fallback.conf \
        ${D}${sysconfdir}/systemd/resolved.conf.d/securepi-firewall.conf

    install -d ${D}${systemd_system_unitdir}
    install -m 0644 ${WORKDIR}/securepi-firewall.service ${D}${systemd_system_unitdir}/

    for UNIT in systemd-networkd systemd-resolved systemd-timesyncd rauc securepi-update-check; do
        install -d ${D}${systemd_system_unitdir}/${UNIT}.service.d
        install -m 0644 ${WORKDIR}/${UNIT}-firewall.conf \
            ${D}${systemd_system_unitdir}/${UNIT}.service.d/securepi-firewall.conf
    done
}

FILES:${PN} = "${sysconfdir}/nftables.conf \
               ${sysconfdir}/nftables.d \
               ${sysconfdir}/systemd/resolved.conf.d \
               ${systemd_system_unitdir}"
