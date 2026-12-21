# TA dev kit matching optee-os 4.11.0: headers, libraries and signing script
# used to build Trusted Applications (optee-examples, our own TAs).
#
# Same as meta-arm's optee-os-tadevkit_4.1.0.bb, which cannot be reused with
# require: PV is computed from the name of the file being parsed, so inside it
# optee-os_${PV}.bb always resolves to optee-os_4.1.0.bb.
require recipes-security/optee/optee-os_4.11.0.bb

SUMMARY = "OP-TEE Trusted OS TA devkit"
DESCRIPTION = "OP-TEE TA devkit for build TAs"

DEPENDS += "python3-pycryptodome-native"

# The dev kit copies TA_SIGN_KEY into its keys/ directory: keep our private
# key out of it. TA recipes pass TA_SIGN_KEY themselves.
EXTRA_OEMAKE += "TA_SIGN_KEY=keys/default_ta.pem"

do_install() {
    install -d ${D}${includedir}/optee/export-user_ta/
    for f in ${B}/export-ta_${OPTEE_ARCH}/* ; do
        cp -aR $f ${D}${includedir}/optee/export-user_ta/
    done
}

do_deploy() {
    echo "Do not inherit do_deploy from optee-os."
}

FILES:${PN} = "${includedir}/optee/"

# Build paths are currently embedded
INSANE_SKIP:${PN}-dev += "buildpaths"
