SUMMARY = "SecurePi RAUC update bundle"
DESCRIPTION = "Signed verity bundle with the root filesystem (dm-verity \
image) and the boot partition (signed boot.img) for the inactive slot."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

inherit bundle

RAUC_BUNDLE_COMPATIBLE = "securepi-raspberrypi5"
RAUC_BUNDLE_VERSION = "${DISTRO_VERSION}"
RAUC_BUNDLE_DESCRIPTION = "SecurePi system update"
RAUC_BUNDLE_FORMAT = "verity"

# Checked against the rollback floor before the bundle is installed
RAUC_META_SECTIONS = "securepi"
RAUC_META_securepi[security-version] = "${SECUREPI_SECURITY_VERSION}"
# The manifest is written in do_configure, which does not track flags
do_configure[vardeps] += "SECUREPI_SECURITY_VERSION"

RAUC_BUNDLE_SLOTS = "rootfs boot"

RAUC_SLOT_rootfs = "securepi-image"
RAUC_SLOT_rootfs[fstype] = "ext4.verity"
# ext4 data followed by its hash tree, written raw: .img maps to a raw image
RAUC_SLOT_rootfs[rename] = "rootfs.img"

RAUC_SLOT_boot = "securepi-bootimg"
RAUC_SLOT_boot[type] = "file"
RAUC_SLOT_boot[file] = "boot-slot.vfat"
RAUC_SLOT_boot[rename] = "boot-slot.vfat"

# Bundle signing key, issued by the RAUC CA in the device keyring.
# The .key file is git-ignored and must be present on the build host.
RAUC_KEY_FILE = "${TOPDIR}/../keys/rauc-signing/securepi-rauc-key.key"
RAUC_CERT_FILE = "${TOPDIR}/../keys/rauc-signing/securepi-rauc-key.crt"
RAUC_KEYRING_FILE = "${TOPDIR}/../keys/rauc-signing/securepi-rauc-ca.crt"
