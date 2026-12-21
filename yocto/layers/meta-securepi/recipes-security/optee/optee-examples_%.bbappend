# meta-arm's optee.inc defaults COMPATIBLE_MACHINE to "invalid": allow the Pi 5
COMPATIBLE_MACHINE = "raspberrypi5"

# Sign the example TAs with our TA key (see OPTEE_TA_SIGN_KEY)
EXTRA_OEMAKE += "TA_SIGN_KEY=${OPTEE_TA_SIGN_KEY}"
do_compile[file-checksums] += "${OPTEE_TA_SIGN_KEY}:True"
