FILESEXTRAPATHS:prepend := "${THISDIR}/files:"

# BUSYBOX_SPLIT_SUID=0 prevents BusyBox from creating /usr/bin/busybox.suid
# The .cfg fragment alone is insufficient: this variable controls the install step
BUSYBOX_SPLIT_SUID = "0"

SRC_URI:append = " file://suid-disable.cfg"
