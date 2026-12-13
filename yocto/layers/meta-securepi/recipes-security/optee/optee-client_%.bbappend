# tee-supplicant serves the secure world from Linux (loads TA files, stores
# secure storage blobs). meta-arm only ships the template unit: enable the
# instance for the privileged device the OP-TEE driver creates.
SYSTEMD_SERVICE:${PN} = "tee-supplicant@teepriv0.service"
