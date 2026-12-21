# OP-TEE OS for the Raspberry Pi 5 (secure world, runs at S-EL1).
#
# The rpi5 platform (plat-rpi5) is upstream since OP-TEE 4.9; meta-arm
# scarthgap only ships 4.1. The base recipe (.inc) comes from meta-arm.
#
# The Pi 5 has no TrustZone memory controller: secure RAM (CFG_TZDRAM_START,
# 0x1D000000) is only kept away from Linux by a reserved-memory node, not by
# hardware. It also has no hardware unique key, so secure storage is bound to
# a fixed key. Use this for learning, not to protect real secrets.

require recipes-security/optee/optee-os.inc

DEPENDS += "dtc-native"

SRCREV = "f54190f22611dd5ad5d22546fd4209aa100f56bd"

COMPATIBLE_MACHINE = "raspberrypi5"
OPTEEMACHINE = "rpi5"

# The core ASLR seed is read from /secure-chosen/kaslr-seed in the DTB before
# the MMU is on. The Pi firmware DTB has no such node, so the offset would
# always be 0: skip the early DTB parse.
EXTRA_OEMAKE += "CFG_CORE_ASLR=n"

# No RNG driver on plat-rpi5: seed the PRNG from the SoC hardware RNG instead
# of the time since boot, which repeats across boots and devices
FILESEXTRAPATHS:prepend := "${THISDIR}/files:"
SRC_URI += "file://0001-rpi5-seed-the-PRNG-from-the-iProc-RNG200-hardware-RNG.patch"

# Sign the in-tree TAs with our key and embed its public half: OP-TEE then
# refuses TAs signed with the default development key
EXTRA_OEMAKE += "TA_SIGN_KEY=${OPTEE_TA_SIGN_KEY}"
do_compile[file-checksums] += "${OPTEE_TA_SIGN_KEY}:True"
