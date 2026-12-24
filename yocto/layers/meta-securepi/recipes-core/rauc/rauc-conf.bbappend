# Our system.conf, and the RAUC CA as the keyring: only bundles signed by a
# certificate from this CA are installed
FILESEXTRAPATHS:prepend := "${THISDIR}/files:"
FILESEXTRAPATHS:prepend = "${TOPDIR}/../keys/rauc-signing:"
RAUC_KEYRING_FILE = "securepi-rauc-ca.crt"
