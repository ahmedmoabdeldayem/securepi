# SecurePi image recipe: hardened Raspberry Pi 5 image.
#
# Usage: bitbake securepi-image

require recipes-core/images/core-image-minimal.bb

# Run setfiles at image creation time to label every file in the rootfs.
# Falls back to /.autorelabel (first-boot relabel) if setfiles fails.
inherit selinux-image

# Our own layout: rootfs partition is the dm-verity image (data + hash tree).
# .wks.in so ${IMGDEPLOYDIR}/${IMAGE_LINK_NAME} are expanded by bitbake.
WKS_FILE = "securepi.wks.in"
# Boot slots A and B hold only the signed boot.img and its signature. The
# autoboot partition gets the default IMAGE_BOOT_FILES.
IMAGE_BOOT_FILES_label-boot_a = "boot.img boot.sig"
IMAGE_BOOT_FILES_label-boot_b = "boot.img boot.sig"
WICVARS:append = " IMAGE_BOOT_FILES_label-boot_a IMAGE_BOOT_FILES_label-boot_b"

SUMMARY = "Hardened embedded Linux image for the Raspberry Pi 5"

# ── Baseline: drop everything we don't need ──
IMAGE_FEATURES:remove = "debug-tweaks allow-root-login post-install-logging"

# ── System hardening ──
IMAGE_INSTALL:append = " sysctl-hardened sudo"
IMAGE_FEATURES:append = " read-only-rootfs"

inherit extrausers
# The login password of the securepi user, as a hash from the file
# SECUREPI_LOGIN_HASH_FILE. There is no default: a shared password would be the
# same on every device. The root filesystem is read-only, so the password is
# fixed at build time.
EXTRA_USERS_PARAMS = "useradd -M -d /home/securepi -s /bin/sh -u 1000 \
    -p '${SECUREPI_LOGIN_HASH}' securepi;"

python () {
    import re
    path = d.getVar('SECUREPI_LOGIN_HASH_FILE')
    if not path:
        raise bb.parse.SkipRecipe("SECUREPI_LOGIN_HASH_FILE is not set. It names a file with the "
                                  "password hash of the securepi user, see SECURITY.md")
    # Parse again when the password changes, the file is outside the layer
    bb.parse.mark_dependency(d, path)
    if not os.path.isfile(path):
        bb.fatal("SECUREPI_LOGIN_HASH_FILE: %s does not exist" % path)
    with open(path) as f:
        login_hash = f.read().strip()
    if not re.fullmatch(r'\$6\$(rounds=[0-9]+\$)?[./0-9A-Za-z]{8,16}\$[./0-9A-Za-z]{86}', login_hash):
        bb.fatal("SECUREPI_LOGIN_HASH_FILE: %s holds no SHA-512 password hash (openssl passwd -6)" % path)
    # The shell that runs useradd must not expand the dollar signs
    d.setVar('SECUREPI_LOGIN_HASH', login_hash.replace('$', '\\$'))
}

# ── Trusted execution (OP-TEE) ──
# tee-supplicant + libteec (client side), example client apps and their TAs,
# and the device identity key TA with its client
IMAGE_INSTALL:append = " optee-client optee-examples securepi-keystore"

# ── SELinux (mandatory access control) ──
# Base refpolicy + SELinux tooling
IMAGE_INSTALL:append = " packagegroup-core-selinux"
# Custom policy module (securepi.te)
IMAGE_INSTALL:append = " securepi-selinux-policy"
# Example confined service
IMAGE_INSTALL:append = " securepi-logger"

# Load custom .pp modules into the policy store after packages are installed
# but BEFORE selinux-image.bbclass runs setfiles, so our file_contexts are
# included in the labeling pass.
#
# Why not semodule -p $D directly?
# semodule reads semanage.conf from $D/etc/selinux/ which points to the target's
# (ARM) HLL pp binary.  Running an ARM binary on the x86 build host fails.
# Instead we mirror what refpolicy_common.inc does: use the NATIVE pp binary to
# convert .pp → CIL ourselves, place CIL in the store, then call semodule -n -B
# with a temporary semanage.conf pointing to native tools for the final compile.
do_rootfs[depends] += "policycoreutils-native:do_populate_sysroot bzip2-replacement-native:do_populate_sysroot"

selinux_load_modules() {
    STORE=${IMAGE_ROOTFS}/var/lib/selinux/targeted/active/modules/100
    HLL_BIN=${STAGING_DIR_NATIVE}${prefix}/libexec/selinux/hll/pp
    SEMANAGE=${IMAGE_ROOTFS}/etc/selinux/semanage.conf

    if [ ! -d "$STORE" ]; then
        echo "WARNING: SELinux module store not found at $STORE. Skipping"
        return 0
    fi
    if [ ! -x "$HLL_BIN" ]; then
        echo "WARNING: native pp binary not found at $HLL_BIN. Skipping"
        return 0
    fi

    for pp in ${IMAGE_ROOTFS}/usr/share/selinux/targeted/securepi*.pp; do
        [ -f "$pp" ] || continue
        MOD_NAME=$(basename "$pp" .pp)
        MOD_DIR="$STORE/$MOD_NAME"
        mkdir -p "$MOD_DIR"
        printf '%s' 'cil' > "$MOD_DIR/lang_ext"
        "$HLL_BIN" "$pp" > "$MOD_DIR/cil" \
            || { echo "WARNING: HLL conversion failed for $pp"; continue; }
        cp "$pp" "$MOD_DIR/hll"
        echo "Added module to store: $MOD_NAME"
    done

    # Optional SSH logs the securepi user in like the console (unconfined_t),
    # which the reference policy only allows with this boolean
    if [ "${SECUREPI_SSH}" = "1" ]; then
        echo "ssh_sysadm_login=1" >> ${IMAGE_ROOTFS}/var/lib/selinux/targeted/active/booleans.local
    fi

    # Without these, root could load a policy that allows everything, which is
    # the same as permissive mode. They are in effect as soon as init has loaded
    # the policy, and nothing but a reboot could turn them off. Left off in
    # builds for writing policy.
    if [ "${SECUREPI_SELINUX_DEVELOP}" != "1" ]; then
        echo "secure_mode_policyload=1" >> ${IMAGE_ROOTFS}/var/lib/selinux/targeted/active/booleans.local
        echo "secure_mode_setbool=1" >> ${IMAGE_ROOTFS}/var/lib/selinux/targeted/active/booleans.local
    fi

    # Rebuild the compiled policy binary.  Temporarily replace semanage.conf so
    # libsemanage uses native setfiles / sefcontext_compile, not the ARM copies.
    cp "$SEMANAGE" "${SEMANAGE}.bak"
    {
        echo 'module-store = direct'
        echo '[setfiles]'
        echo "path = ${STAGING_DIR_NATIVE}${base_sbindir_native}/setfiles"
        echo 'args = -q -c $@ $<'
        echo '[end]'
        echo '[sefcontext_compile]'
        echo "path = ${STAGING_DIR_NATIVE}${sbindir_native}/sefcontext_compile"
        echo 'args = $@'
        echo '[end]'
        echo ''
        echo 'policy-version = 33'
        echo 'store-root = "/var/lib/selinux"'
    } > "$SEMANAGE"
    # Capture stderr: libsemanage emits "Error while fetching users" when the
    # rootfs has no home dirs, which is harmless but trips Yocto's log_check.
    # The task runs with set -e, so the exit status is taken with || or a
    # failure would end the function before its message is printed.
    SMOD_RC=0
    SMOD_OUT=$(semodule -n -s targeted -B -p ${IMAGE_ROOTFS} 2>&1) || SMOD_RC=$?
    mv "${SEMANAGE}.bak" "$SEMANAGE"
    # An image must not ship with a policy that is missing our modules
    if [ $SMOD_RC -ne 0 ]; then
        bbfatal "semodule policy rebuild failed: $SMOD_OUT"
    fi
}
ROOTFS_POSTPROCESS_COMMAND += "selinux_load_modules; "

# ── Secure storage ──
# LUKS + dm-verity tooling
IMAGE_INSTALL:append = " cryptsetup e2fsprogs-mke2fs"
# TPM 2.0 tooling. No tpm2-abrmd: the in-kernel resource manager
# (/dev/tpmrm0) does the same job, so a root D-Bus daemon would only add attack
# surface. PACKAGE_EXCLUDE fails the build if anything ever pulls it back in.
IMAGE_INSTALL:append = " tpm2-tools libtss2-tcti-device kernel-modules"
PACKAGE_EXCLUDE += "tpm2-abrmd"
# TPM-backed LUKS auto-unlock service
IMAGE_INSTALL:append = " tpm-luks-unlock"
# Persistent TPM attestation key and PCR quotes
IMAGE_INSTALL:append = " tpm-attest"

# ── Secure boot ──
# EEPROM signing + OTP provisioning tools
IMAGE_INSTALL:append = " rpi-eeprom raspi-utils flashrom"
# Planned: OP-TEE trusted execution environment (requires meta-arm in kas.yml)
# IMAGE_INSTALL:append = " optee-client optee-os"

# RAUC A/B updates with the Raspberry Pi firmware tryboot backend
IMAGE_INSTALL:append = " rauc securepi-update"

# Deny-by-default firewall: no inbound connections, outbound only for named services
IMAGE_INSTALL:append = " securepi-firewall"

# The journal survives reboots on the encrypted data partition
IMAGE_INSTALL:append = " securepi-journal"

# Evidence collection for incident response
IMAGE_INSTALL:append = " securepi-ir"

# glib only recommends the MIME database, a desktop tool nothing here uses
BAD_RECOMMENDATIONS += "shared-mime-info"

# Programs that do not need root rights on this device lose their SUID bit:
# root is locked, sudo is the way to root, nothing mounts as a user, and the
# SELinux sandbox is not used. The D-Bus activation helper stays SUID but only
# the message bus may run it. The build fails if any other SUID or SGID file
# appears, so a new package cannot add one unnoticed. It runs right before
# the image is written: read-only-rootfs removes some packages (shadow among
# them) only after the rootfs postprocess commands.
SECUREPI_SUID_DROP = "/usr/bin/su.shadow /usr/bin/newgrp.shadow \
                      /usr/bin/mount.util-linux /usr/bin/umount.util-linux \
                      /usr/sbin/seunshare"
SECUREPI_SUID_ALLOWED = "/usr/bin/sudo /usr/sbin/unix_chkpwd \
                         /usr/libexec/dbus-daemon-launch-helper"
securepi_suid() {
    for f in ${SECUREPI_SUID_DROP}; do
        [ -e ${IMAGE_ROOTFS}$f ] && chmod u-s,g-s ${IMAGE_ROOTFS}$f
    done
    chmod 4754 ${IMAGE_ROOTFS}/usr/libexec/dbus-daemon-launch-helper
    for f in $(cd ${IMAGE_ROOTFS} && find . -xdev -type f \( -perm -4000 -o -perm -2000 \) | sed 's/^\.//'); do
        case " ${SECUREPI_SUID_ALLOWED} " in
            *" $f "*) ;;
            *) bbfatal "Unexpected SUID or SGID file in the image: $f" ;;
        esac
    done
}
IMAGE_PREPROCESS_COMMAND:append = " securepi_suid; "

# Optional log upload over mutual TLS (SECUREPI_LOG_UPLOAD)
IMAGE_INSTALL:append = "${@' securepi-log-upload' if d.getVar('SECUREPI_LOG_UPLOAD') == '1' else ''}"
# Optional signed health reports (SECUREPI_TELEMETRY)
IMAGE_INSTALL:append = "${@' securepi-telemetry' if d.getVar('SECUREPI_TELEMETRY') == '1' else ''}"
# Optional security alerts (SECUREPI_ALERT)
IMAGE_INSTALL:append = "${@' securepi-alert' if d.getVar('SECUREPI_ALERT') == '1' else ''}"

# Optional key-only SSH (SECUREPI_SSH in the distro configuration)
IMAGE_INSTALL:append = "${@' securepi-ssh' if d.getVar('SECUREPI_SSH') == '1' else ''}"

IMAGE_INSTALL:append = " securepi-banner"

# /etc/fstab ends up unlabeled after the image build: setfiles appears to run
# before some late step recreates the file. Use setfattr to stamp the xattr
# directly; this bypasses the setfiles policy chain entirely.
# attr-native provides setfattr; do_image dependency makes it available here.
do_image[depends] += "attr-native:do_populate_sysroot"
do_image_wic[depends] += "tpm-overlay:do_deploy"
do_image_wic[depends] += "securepi-bootimg:do_deploy"

selinux_label_fstab() {
    if [ -f "${IMAGE_ROOTFS}/etc/fstab" ]; then
        setfattr -n security.selinux \
            -v "system_u:object_r:etc_t:s0" \
            "${IMAGE_ROOTFS}/etc/fstab" || \
            echo "WARNING: setfattr on fstab failed"
    fi
}
IMAGE_PREPROCESS_COMMAND:append = " selinux_label_fstab; "

# Session-wide environment, set by pam_env (login: "session pam_env.so readenv=1")
# from /etc/environment, independent of the shell. /etc/profile.d does NOT work
# here: meta-selinux replaces busybox applet links with "#!/usr/bin/busybox"
# wrapper scripts, so login's "-sh" loses its dash and the shell is never a login
# shell (never reads /etc/profile). sudo keeps both via env_keep (securepi-sudo).
#   DM_DISABLE_UDEV: mdev never posts the dm udev semaphore, so cryptsetup and
#     veritysetup would hang forever waiting for it.
#   TPM2TOOLS_TCTI: tpm2-tools talk straight to the in-kernel resource manager.
# Appended after install because /etc/environment is owned by pam-plugin-env.
securepi_environment() {
    printf '%s\n' 'DM_DISABLE_UDEV=1' 'TPM2TOOLS_TCTI=device:/dev/tpmrm0' \
        >> ${IMAGE_ROOTFS}${sysconfdir}/environment
}
ROOTFS_POSTPROCESS_COMMAND += "securepi_environment; "
