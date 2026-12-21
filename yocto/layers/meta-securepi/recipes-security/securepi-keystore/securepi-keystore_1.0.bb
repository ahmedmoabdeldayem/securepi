SUMMARY = "Device identity key held in an OP-TEE trusted application"
DESCRIPTION = "Trusted application that generates an ECDSA P-256 key pair \
inside OP-TEE and keeps it in secure storage, and a Linux client that reads \
the public key and asks for signatures. The private key never leaves the \
secure world."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

# The TA dev kit signs the TA with python3-cryptography
DEPENDS = "optee-client optee-os-tadevkit python3-cryptography-native"

inherit python3native

require recipes-security/optee/optee.inc

COMPATIBLE_MACHINE = "raspberrypi5"

SRC_URI = "file://ta/Makefile \
           file://ta/sub.mk \
           file://ta/user_ta_header_defines.h \
           file://ta/securepi_keystore_ta.c \
           file://ta/include/securepi_keystore_ta.h \
           file://host/main.c \
          "

S = "${WORKDIR}"

TA_UUID = "d944d03b-5261-47a4-b220-b7263713f992"

do_compile() {
    # The TA links against the dev kit's own libraries, not the target's
    oe_runmake -C ${S}/ta CROSS_COMPILE=${HOST_PREFIX} \
        TA_DEV_KIT_DIR=${TA_DEV_KIT_DIR} TA_SIGN_KEY=${OPTEE_TA_SIGN_KEY} \
        LDFLAGS=""

    ${CC} ${CFLAGS} -Wall -I${S}/ta/include ${LDFLAGS} \
        -o ${B}/securepi-keystore ${S}/host/main.c -lteec
}

do_compile[file-checksums] += "${OPTEE_TA_SIGN_KEY}:True"

do_install() {
    install -d ${D}${nonarch_base_libdir}/optee_armtz
    install -m 0444 ${S}/ta/${TA_UUID}.ta ${D}${nonarch_base_libdir}/optee_armtz/

    install -d ${D}${bindir}
    install -m 0755 ${B}/securepi-keystore ${D}${bindir}/securepi-keystore
}

FILES:${PN} += "${nonarch_base_libdir}/optee_armtz/"

# The TA is built for this machine's OP-TEE
PACKAGE_ARCH = "${MACHINE_ARCH}"
