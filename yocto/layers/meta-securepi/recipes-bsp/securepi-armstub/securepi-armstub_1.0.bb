# armstub for the Raspberry Pi 5: TF-A BL31 with OP-TEE appended.
#
# The GPU firmware loads one armstub file to address 0 (armstub= in
# config.txt) and starts all CPUs in it. There is no BL2 stage to load OP-TEE,
# so the patched BL31 copies the OP-TEE image it finds at OPTEE_IMAGE_OFFSET
# into secure DRAM itself. The file goes into the signed boot.img, so the
# secure world is covered by the boot.img signature and its PCR 8 measurement.
#
# Layout (file offset == physical address):
#   0x00000  BL31 (must end below 0x80000, BL31_LIMIT)
#   0x80000  OP-TEE tee-raw.bin (at most 1 MiB)

SUMMARY = "TF-A BL31 with OP-TEE appended, loaded as the RPi5 armstub"
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

COMPATIBLE_MACHINE = "raspberrypi5"

inherit deploy nopackages

# Must match RPI_OPTEE_IMAGE_BASE and RPI_OPTEE_IMAGE_SIZE in the TF-A patch
OPTEE_IMAGE_OFFSET = "524288"
OPTEE_IMAGE_MAX = "1048576"
ARMSTUB_NAME = "bl31-optee.bin"

do_deploy[depends] += " \
    trusted-firmware-a:do_deploy \
    optee-os:do_deploy \
"

do_deploy() {
    BL31="${DEPLOY_DIR_IMAGE}/bl31-rpi5.bin"
    TEE="${DEPLOY_DIR_IMAGE}/optee/tee-raw.bin"
    [ -f "${BL31}" ] || bbfatal "${BL31} not found"
    [ -f "${TEE}" ] || bbfatal "${TEE} not found"

    BL31_SIZE=$(stat -c %s "${BL31}")
    TEE_SIZE=$(stat -c %s "${TEE}")
    [ ${BL31_SIZE} -le ${OPTEE_IMAGE_OFFSET} ] || \
        bbfatal "BL31 is ${BL31_SIZE} bytes and would overlap OP-TEE at ${OPTEE_IMAGE_OFFSET}"
    [ ${TEE_SIZE} -le ${OPTEE_IMAGE_MAX} ] || \
        bbfatal "tee-raw.bin is ${TEE_SIZE} bytes, BL31 only copies ${OPTEE_IMAGE_MAX}"

    OUT="${WORKDIR}/${ARMSTUB_NAME}"
    cp "${BL31}" "${OUT}"
    dd if="${TEE}" of="${OUT}" bs=1 seek=${OPTEE_IMAGE_OFFSET} conv=notrunc status=none

    install -m 0644 "${OUT}" "${DEPLOYDIR}/${ARMSTUB_NAME}"
    bbnote "${ARMSTUB_NAME}: BL31 ${BL31_SIZE} bytes, OP-TEE ${TEE_SIZE} bytes at ${OPTEE_IMAGE_OFFSET}"
}

addtask deploy after do_configure before do_build
