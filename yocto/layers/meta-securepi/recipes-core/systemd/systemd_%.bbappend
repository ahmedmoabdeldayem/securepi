FILESEXTRAPATHS:prepend := "${THISDIR}/files:"

# Drop-in to make systemd-rfkill start after var-volatile-lib.service (from
# volatile-binds) has made /var/lib writable. Without this, rfkill races the
# bind mount at boot and fails to create /var/lib/systemd/rfkill/.
SRC_URI:append = " file://rfkill-after-volatile-binds.conf"

# Hardware watchdog for PID 1, see the file for why
SRC_URI:append = " file://10-securepi-watchdog.conf"

do_install:append() {
    install -d ${D}${systemd_unitdir}/system/systemd-rfkill.service.d
    install -m 0644 ${WORKDIR}/rfkill-after-volatile-binds.conf \
        ${D}${systemd_unitdir}/system/systemd-rfkill.service.d/rfkill-after-volatile-binds.conf

    install -d ${D}${sysconfdir}/systemd/system.conf.d
    install -m 0644 ${WORKDIR}/10-securepi-watchdog.conf \
        ${D}${sysconfdir}/systemd/system.conf.d/10-securepi-watchdog.conf
}

FILES:${PN}:append = " ${sysconfdir}/systemd/system.conf.d/10-securepi-watchdog.conf"
