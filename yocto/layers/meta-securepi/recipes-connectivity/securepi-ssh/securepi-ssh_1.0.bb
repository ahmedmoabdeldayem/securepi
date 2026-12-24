SUMMARY = "Hardened SSH access"
DESCRIPTION = "Key-only OpenSSH server for the securepi user. The allowed \
public keys come from SECUREPI_SSH_AUTHORIZED_KEYS at build time and live on \
the read-only root, the host key on the encrypted data partition, and the \
firewall accepts port 22 from the local network only. Installed only when \
SECUREPI_SSH = \"1\"."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://sshdgenkeys-securedata.conf \
           file://ssh.nft"

inherit allarch

RDEPENDS:${PN} = "openssh-sshd openssh-keygen tpm-luks-unlock securepi-firewall"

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

    install -d ${D}${systemd_system_unitdir}/sshdgenkeys.service.d
    install -m 0644 ${WORKDIR}/sshdgenkeys-securedata.conf \
        ${D}${systemd_system_unitdir}/sshdgenkeys.service.d/securedata.conf

    install -d ${D}${sysconfdir}/nftables.d
    install -m 0600 ${WORKDIR}/ssh.nft ${D}${sysconfdir}/nftables.d/ssh.nft
}

FILES:${PN} = "${sysconfdir}/ssh/authorized_keys ${sysconfdir}/nftables.d ${systemd_system_unitdir}"
