# Secure world boot files for the Raspberry Pi 5: TF-A BL31 and OP-TEE.
#
# The GPU firmware loads one armstub file to address 0 (armstub= in
# config.txt) and starts all CPUs in it. It also places the kernel image at
# 0x80000 (BL31 starts U-Boot there), so anything in the armstub past 512 KiB
# is overwritten. There is no BL2 stage to load OP-TEE, so it is staged in the
# kernel file instead, which the firmware loads whole to kernel_address
# (0x200000):
#
#   bl31.bin           0x000000  BL31 (the armstub, deployed by TF-A)
#   kernel_2712.img    0x200000  U-Boot
#                      0x300000  OP-TEE tee-raw.bin (at most 1 MiB)
#
# The patched BL31 copies OP-TEE into secure DRAM before it starts U-Boot.
# Both files go into the signed boot.img, so the secure world is covered by
# the boot.img signature and its PCR 8 measurement.

SUMMARY = "TF-A BL31 armstub and U-Boot with OP-TEE staged for the RPi5"
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

COMPATIBLE_MACHINE = "raspberrypi5"

inherit deploy nopackages

# Must match RPI_OPTEE_IMAGE_BASE - kernel_address and RPI_OPTEE_IMAGE_SIZE
# in the TF-A patch
OPTEE_IMAGE_OFFSET = "1048576"
OPTEE_IMAGE_MAX = "1048576"
# The kernel image is placed at 0x80000, right after this much armstub
ARMSTUB_MAX = "524288"

do_deploy[depends] += " \
    trusted-firmware-a:do_deploy \
    optee-os:do_deploy \
    u-boot:do_deploy \
"

do_deploy() {
    BL31="${DEPLOY_DIR_IMAGE}/bl31-rpi5.bin"
    TEE="${DEPLOY_DIR_IMAGE}/optee/tee-raw.bin"
    UBOOT="${DEPLOY_DIR_IMAGE}/u-boot.bin"
    for F in "${BL31}" "${TEE}" "${UBOOT}"; do
        [ -f "${F}" ] || bbfatal "${F} not found"
    done

    BL31_SIZE=$(stat -c %s "${BL31}")
    TEE_SIZE=$(stat -c %s "${TEE}")
    UBOOT_SIZE=$(stat -c %s "${UBOOT}")
    [ ${BL31_SIZE} -le ${ARMSTUB_MAX} ] || \
        bbfatal "BL31 is ${BL31_SIZE} bytes, the firmware only keeps ${ARMSTUB_MAX}"
    [ ${UBOOT_SIZE} -le ${OPTEE_IMAGE_OFFSET} ] || \
        bbfatal "U-Boot is ${UBOOT_SIZE} bytes and would overlap OP-TEE at ${OPTEE_IMAGE_OFFSET}"
    [ ${TEE_SIZE} -le ${OPTEE_IMAGE_MAX} ] || \
        bbfatal "tee-raw.bin is ${TEE_SIZE} bytes, BL31 only copies ${OPTEE_IMAGE_MAX}"

    OUT="${WORKDIR}/kernel_2712-optee.img"
    cp "${UBOOT}" "${OUT}"
    dd if="${TEE}" of="${OUT}" bs=1 seek=${OPTEE_IMAGE_OFFSET} conv=notrunc status=none
    install -m 0644 "${OUT}" "${DEPLOYDIR}/kernel_2712-optee.img"
    bbnote "kernel_2712-optee.img: U-Boot ${UBOOT_SIZE} bytes, OP-TEE ${TEE_SIZE} bytes at ${OPTEE_IMAGE_OFFSET}"
}

addtask deploy after do_configure before do_build
