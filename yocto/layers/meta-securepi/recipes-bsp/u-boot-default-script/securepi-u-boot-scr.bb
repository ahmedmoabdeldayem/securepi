SUMMARY = "Empty U-Boot boot script provider for SecurePi"
DESCRIPTION = "meta-raspberrypi's U-Boot depends on a u-boot-default-script \
provider. SecurePi U-Boot boots from its built-in boot command \
(securepi-boot.cfg) and reads no boot.scr, so this provider ships nothing."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

INHIBIT_DEFAULT_DEPS = "1"

inherit nopackages

PROVIDES += "u-boot-default-script"

do_deploy() {
    :
}
addtask do_deploy after do_compile before do_build
