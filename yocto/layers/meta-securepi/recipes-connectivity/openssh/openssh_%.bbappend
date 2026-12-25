FILESEXTRAPATHS:prepend := "${THISDIR}/files:"

# The hardened sshd_config above replaces the stock one. The read-only-rootfs
# variant, which sshd uses on this image, is generated from the stock file
# with host keys in /var/run: replace it as well.
do_install:append() {
    install -m 0600 ${WORKDIR}/sshd_config ${D}${sysconfdir}/ssh/sshd_config
    install -m 0600 ${WORKDIR}/sshd_config ${D}${sysconfdir}/ssh/sshd_config_readonly
}
