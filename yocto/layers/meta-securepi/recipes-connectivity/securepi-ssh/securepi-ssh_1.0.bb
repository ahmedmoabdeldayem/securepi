SUMMARY = "Hardened SSH access"
DESCRIPTION = "Key-only OpenSSH server for the securepi user. The allowed \
public keys come from SECUREPI_SSH_AUTHORIZED_KEYS at build time and live on \
the read-only root. Installed only when SECUREPI_SSH = \"1\"."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

inherit allarch

RDEPENDS:${PN} = "openssh-sshd openssh-keygen"

python () {
    keys = d.getVar('SECUREPI_SSH_AUTHORIZED_KEYS')
    if not keys:
        raise bb.parse.SkipRecipe("SECUREPI_SSH_AUTHORIZED_KEYS is not set")
    if not os.path.isfile(keys):
        bb.fatal("SECUREPI_SSH_AUTHORIZED_KEYS: %s does not exist" % keys)
}

# Rebuild when the key file changes, it is outside the layer
do_install[file-checksums] += "${SECUREPI_SSH_AUTHORIZED_KEYS}:True"

do_install() {
    # Root owns the file and the user cannot write it, so a compromised
    # session cannot add a key of its own (StrictModes checks this)
    install -d -m 0755 ${D}${sysconfdir}/ssh/authorized_keys
    install -m 0644 ${SECUREPI_SSH_AUTHORIZED_KEYS} ${D}${sysconfdir}/ssh/authorized_keys/securepi
}

FILES:${PN} = "${sysconfdir}/ssh/authorized_keys"
