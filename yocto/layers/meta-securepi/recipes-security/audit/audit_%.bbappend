FILESEXTRAPATHS:prepend := "${THISDIR}/files:"
SRC_URI += "file://securepi-audit.rules"

# The root filesystem is read-only, so augenrules cannot merge rules.d into
# audit.rules at boot: both files get the rules here
do_install:append() {
    cat ${WORKDIR}/securepi-audit.rules >> ${D}${sysconfdir}/audit/rules.d/audit.rules
    cat ${WORKDIR}/securepi-audit.rules >> ${D}${sysconfdir}/audit/audit.rules
}
