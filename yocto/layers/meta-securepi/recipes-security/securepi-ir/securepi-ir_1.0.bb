SUMMARY = "Network isolation and evidence collection for incident response"
DESCRIPTION = "Cuts the running device off the network except for SSH from one \
address, and saves processes, connections, file lists, logs and the system \
state of the running device into one archive, whose hashes are signed by the \
TPM attestation key together with a nonce."
LICENSE = "MIT"
LIC_FILES_CHKSUM = "file://${COMMON_LICENSE_DIR}/MIT;md5=0835ade698e0bcf8506ecda2f7b4f302"

SRC_URI = "file://securepi-ir"

S = "${WORKDIR}"

inherit allarch

# findutils and coreutils: BusyBox find and stat lack the options used here
RDEPENDS:${PN} = "tpm-attest securepi-firewall findutils coreutils"

do_install() {
    install -d ${D}${sbindir}
    install -m 0750 ${WORKDIR}/securepi-ir ${D}${sbindir}/securepi-ir
}
