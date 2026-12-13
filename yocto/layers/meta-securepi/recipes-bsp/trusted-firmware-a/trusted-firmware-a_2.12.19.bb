# Trusted Firmware-A BL31 for the Raspberry Pi 5, with the OP-TEE dispatcher.
#
# BL31 runs at EL3 (the highest privilege level). It is the secure monitor:
# it handles PSCI (CPU on/off) and switches between the normal world (U-Boot,
# Linux) and the secure world (OP-TEE) on every SMC call.
#
# meta-arm scarthgap ships TF-A 2.10, which has no rpi5 platform. The rpi5
# port is in the 2.12 LTS branch; the base recipe (.inc) comes from meta-arm.

require recipes-bsp/trusted-firmware-a/trusted-firmware-a.inc

# TF-A v2.12.19 (LTS)
SRCREV_tfa = "76518cf4af30cf780263186d2e49f26a7773b786"
SRCBRANCH = "lts-v2.12"

LIC_FILES_CHKSUM += "file://docs/license.rst;md5=0aa74f105b29dcbf98ab77ba0b4eb8d0"

FILESEXTRAPATHS:prepend := "${THISDIR}/files:"
SRC_URI += "file://0001-rpi5-start-OP-TEE-staged-in-the-kernel-file.patch"

COMPATIBLE_MACHINE = "raspberrypi5"

TFA_PLATFORM = "rpi5"
TFA_SPD = "opteed"
TFA_BUILD_TARGET = "bl31"
# Debug build: BL31 logs every boot step to the debug UART (still fits below
# BL31_LIMIT, 0x80000).
TFA_DEBUG = "1"
