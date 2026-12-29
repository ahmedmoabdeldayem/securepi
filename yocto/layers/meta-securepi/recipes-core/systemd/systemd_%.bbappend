FILESEXTRAPATHS:prepend := "${THISDIR}/files:"

# Forward Secure Sealing of the journal needs libgcrypt, which the recipe
# leaves out by default (journalctl: "Compiled without forward-secure
# sealing support")
PACKAGECONFIG:append = " gcrypt"

# systemd-journal-upload (curl) for the optional log upload
PACKAGECONFIG:append = "${@' journal-upload' if d.getVar('SECUREPI_LOG_UPLOAD') == '1' else ''}"

# gcrypt also turns on DNSSEC validation in the resolver: off, see the file
SRC_URI:append = " file://resolved-dnssec.conf"

# Drop-in to make systemd-rfkill start after var-volatile-lib.service (from
# volatile-binds) has made /var/lib writable. Without this, rfkill races the
# bind mount at boot and fails to create /var/lib/systemd/rfkill/.
SRC_URI:append = " file://rfkill-after-volatile-binds.conf"

# Hardware watchdog for PID 1, see the file for why
SRC_URI:append = " file://10-securepi-watchdog.conf"

# Wired network: no DNS servers from router advertisements or DHCPv6, and
# IPv6 addresses not derived from the MAC address, see the file
SRC_URI:append = " file://80-wired-securepi.conf"

do_install:append() {
    install -d ${D}${systemd_unitdir}/system/systemd-rfkill.service.d
    install -m 0644 ${WORKDIR}/rfkill-after-volatile-binds.conf \
        ${D}${systemd_unitdir}/system/systemd-rfkill.service.d/rfkill-after-volatile-binds.conf

    install -d ${D}${sysconfdir}/systemd/system.conf.d
    install -m 0644 ${WORKDIR}/10-securepi-watchdog.conf \
        ${D}${sysconfdir}/systemd/system.conf.d/10-securepi-watchdog.conf

    install -d ${D}${nonarch_libdir}/systemd/resolved.conf.d
    install -m 0644 ${WORKDIR}/resolved-dnssec.conf \
        ${D}${nonarch_libdir}/systemd/resolved.conf.d/securepi-dnssec.conf

    install -d ${D}${nonarch_libdir}/systemd/network/80-wired.network.d
    install -m 0644 ${WORKDIR}/80-wired-securepi.conf \
        ${D}${nonarch_libdir}/systemd/network/80-wired.network.d/securepi.conf
}

FILES:${PN}:append = " ${sysconfdir}/systemd/system.conf.d/10-securepi-watchdog.conf \
                       ${nonarch_libdir}/systemd/network/80-wired.network.d \
                       ${nonarch_libdir}/systemd/resolved.conf.d"
