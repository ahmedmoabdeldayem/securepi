# Remove the default /etc/issue and /etc/issue.net. securepi-banner provides /etc/issue.
do_install:append() {
    rm -f ${D}${sysconfdir}/issue
    rm -f ${D}${sysconfdir}/issue.net
}

# The root filesystem is read-only, the RAM filesystems are not: mount them
# noexec, so that a program someone writes there cannot be started. Only root
# creates directories in /var/volatile. systemd mounts /dev/shm itself and
# applies the options from here (systemd-remount-fs.service). /tmp and
# /run/user are set in the systemd recipe.
do_install:append() {
    FSTAB="${D}${sysconfdir}/fstab"
    sed -i -E \
        -e '/^tmpfs[[:space:]]+\/run[[:space:]]/s/mode=0755,nodev,nosuid/&,noexec/' \
        -e '/^tmpfs[[:space:]]+\/var\/volatile[[:space:]]/s/defaults/&,mode=0755,nosuid,nodev,noexec/' \
        "$FSTAB"
    echo "tmpfs                /dev/shm             tmpfs      mode=1777,nosuid,nodev,noexec 0  0" >> "$FSTAB"
    [ "$(grep -c '^tmpfs.*noexec' "$FSTAB")" = 3 ] || bbfatal "fstab: not every RAM filesystem is noexec"
}
