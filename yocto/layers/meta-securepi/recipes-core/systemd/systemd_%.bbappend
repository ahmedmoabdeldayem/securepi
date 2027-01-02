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

# No programs from the RAM filesystems users can write to (the others are in
# /etc/fstab, see base-files)
SRC_URI:append = " file://tmp-noexec.conf file://user-runtime-dir-noexec.conf"

# PID 1 leaks two netlink replies per NFTSet= change, see the patch
SRC_URI:append = " file://0001-sd-netlink-do-not-request-ACKs-for-nfnl-batch-begin-and-end.patch"

# Entries moved from RAM to the sealed journal at boot fail the verification
# without this, see the patch
SRC_URI:append = " file://0002-sd-journal-append-seal-tags-when-copying-entries.patch"

# Memory and process limits, see the files
SRC_URI:append = " file://memory-service.conf file://memory-luks-unlock.conf file://limits-user-slice.conf"

do_install:append() {
    install -d ${D}${systemd_unitdir}/system/service.d
    install -m 0644 ${WORKDIR}/memory-service.conf \
        ${D}${systemd_unitdir}/system/service.d/20-securepi-memory.conf
    install -d ${D}${systemd_unitdir}/system/tpm-luks-unlock.service.d
    install -m 0644 ${WORKDIR}/memory-luks-unlock.conf \
        ${D}${systemd_unitdir}/system/tpm-luks-unlock.service.d/50-securepi-memory.conf
    install -d ${D}${systemd_unitdir}/system/user-.slice.d
    install -m 0644 ${WORKDIR}/limits-user-slice.conf \
        ${D}${systemd_unitdir}/system/user-.slice.d/50-securepi-limits.conf

    install -d ${D}${systemd_unitdir}/system/tmp.mount.d
    install -m 0644 ${WORKDIR}/tmp-noexec.conf \
        ${D}${systemd_unitdir}/system/tmp.mount.d/securepi-noexec.conf

    install -d ${D}${systemd_unitdir}/system/user-runtime-dir@.service.d
    install -m 0644 ${WORKDIR}/user-runtime-dir-noexec.conf \
        ${D}${systemd_unitdir}/system/user-runtime-dir@.service.d/securepi-noexec.conf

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
