<p align="center">
  <img src=".github/banner.svg" alt="SecurePi" width="520">
</p>

# SecurePi

A hardened embedded Linux image for the Raspberry Pi 5, built with Yocto (Scarthgap 5.0 LTS). Each security control in this README is a recipe or config in the `meta-securepi` layer, was tested on real hardware, and exists to stop a specific attack.

Status values used below: **Done** (implemented and tested on hardware), **In progress**, **Planned**.

## Threat model

The device is meant to sit in the field as an IoT edge node. The attacker is assumed to be able to:

- **Hold the device.** Pull the SD card, read or rewrite it on another machine, clip a logic analyzer onto the GPIO/TPM header, power cycle it at will ("evil maid").
- **Get a root shell** through a service bug, a supply-chain problem or the serial console.
- **Sit on the network** and spoof, redirect, flood or intercept traffic.

No single control is trusted on its own. Secure boot assumes someone will try to swap the kernel, dm-verity assumes they will edit the root filesystem, the TPM assumes they will clone the disk, SELinux assumes they will get root anyway, and the TPM session encryption assumes they will probe the bus.

## Overview

| Layer | Control | Stops | Status |
|---|---|---|---|
| Boot ROM to EEPROM | Signed bootcode and EEPROM, key hash burned into OTP | Running attacker firmware | Done |
| EEPROM to U-Boot | Signed `boot.img` (FAT image of the boot partition) | Editing the kernel, DTB, U-Boot or config on the SD card | Done |
| U-Boot to kernel | Signed FIT image, public key in U-Boot's control DTB | Booting a modified kernel | Done |
| Root filesystem | dm-verity, root hash inside the signed `boot.img` | Changing any file in the root filesystem | Done |
| Data partition | LUKS2 (AES-XTS), key sealed in the TPM | Reading a copied SD card | Done |
| Key release | Measured boot into PCR 8, key unseals only at the expected value | Booting a modified image to get the data key | Done |
| TPM bus | Salted, encrypted TPM sessions | Sniffing the LUKS key on the SPI bus | Done |
| Attestation | Persistent TPM attestation key, PCR 8 quotes over a verifier nonce | A server trusting a replayed or invented health report | Done |
| Runtime | SELinux in enforcing mode | A compromised process doing anything it wants | Done |
| Kernel | Hardened kernel config and sysctl settings | Memory corruption exploits, info leaks, debug interfaces | Done |
| Attack surface | Minimal distro, no SUID busybox, SUID allowlist, sandboxed services, read-only rootfs | Persistence and privilege escalation | Done |
| Toolchain | Stack protector, FORTIFY_SOURCE, RELRO and BIND_NOW | Stack smashing, GOT overwrites | Done |
| Trusted execution | OP-TEE secure world, confined `tee-supplicant` | Linux, even as root, reading keys held by trusted applications | Done |
| Updates | RAUC A/B with signed verity bundles, version check and TPM rollback floor, automatic rollback, per-slot TPM-sealed data key, confined updater | Unsigned, tampered, older or broken updates | Done |
| Network | nftables deny by default, in and out, egress and name lookups tied to services, no DNS from router advertisements, random IPv6 addresses | Remote access, a compromised service reaching the network, phoning home or tunnelling data through DNS, forged DNS servers on the LAN | Done |
| Remote access | Optional SSH, off by default: keys only, one user, no forwarding, host key on the encrypted partition, LAN only and rate limited | Password guessing, stolen or changing host keys, tunnels through the device | Done |
| Logging | One persistent journal on the encrypted partition, size limit, Forward Secure Sealing | Traces lost on reboot, logs read from a removed SD card, silent changes to sealed entries | Done |
| Remote logging | Optional upload of the journal over mutual TLS, client key created inside the TPM and certified by the attestation key | Logs read or forged on the network, evidence deleted on the device | Done |
| Security alerts | Optional push every 5 minutes of failed SSH logins, SELinux denials, failed services and updates, a full or missing data partition; hourly heartbeat to a dead man's switch; own user and SELinux domain, HTTPS with a verified certificate | Attacks and faults nobody notices, a device or alert service that went silent | Done |
| Incident response | `securepi-ir`: cut the running device off the network except for one SSH address, save its state in an archive signed by the TPM | An intruder reaching further or sending data out, evidence lost in a reboot or changed later | Done |
| Telemetry | Optional health report every 10 minutes over mutual TLS, signed by the TPM together with PCR 8 and a nonce of the receiver | Forged, replayed or altered health reports, a device running unexpected software, a silent device | Done |

## 1. Secure boot chain

The device runs only software signed with the owner's key, and the check is anchored in fuses that cannot be rewritten.

```
BCM2712 boot ROM  verifies  bootcode / EEPROM      (RSA signature, key hash in OTP)
EEPROM            verifies  boot.img               (signed FAT image of the boot partition)
U-Boot            verifies  fitImage (kernel+DTB)  (FIT signature, key in the control DTB, both inside boot.img)
```

| Control | What it prevents | Where |
|---|---|---|
| Public key hash burned into OTP | The root of trust is in one-time-programmable fuses. Reflashing the SD card or the SPI flash cannot change which key the chip trusts. | `securepi.conf`, `rpi-eeprom` bbappend |
| Signed `boot.img` | In secure boot mode the EEPROM refuses a boot partition with a bad signature, so `config.txt`, `cmdline.txt`, the DTB and U-Boot cannot be edited on the card. | `securepi-bootimg` |
| Signed FIT image | U-Boot checks the kernel and DTB against the key in its own control DTB before booting them. | `u-boot` bbappend, `securepi-fit-signature.cfg` |
| Nothing unsigned in the boot path | U-Boot runs from RAM and cannot read `boot.img`, so it used to load `boot.scr`, `u-boot.dtb`, `fitImage` and `uboot.env` from the unsigned boot partition. Now the firmware loads `u-boot.dtb` and the FIT from `boot.img` to `0x10000000` (`initramfs` in `config.txt`), U-Boot boots from a built-in command, keeps no environment and has no boot script, EFI or legacy image support. The boot partition holds only `boot.img`, `boot.sig` and firmware files that secure boot mode ignores, and PCR 8 covers everything that boots. A build check fails if a U-Boot fragment option is not applied. | `securepi-boot.cfg`, `securepi-bootimg` |

**Use your own signing keys.** The repo only contains example public certificates (`keys/*.crt`), and private keys are never committed. The key that matches the OTP hash cannot be replaced, and an EEPROM signed with the wrong key will brick a locked board. See [SECURITY.md](SECURITY.md).

### SD card layout (A/B slots)

```
p1 autoboot  autoboot.txt: boot_a by default, boot_b once after a tryboot reboot
p2 boot_a    boot.img + boot.sig        p4 root_a   root filesystem + dm-verity
p3 boot_b    boot.img + boot.sig        p5 root_b   root filesystem + dm-verity
p6 data      LUKS2, shared by both slots
```

The same signed `boot.img` works in both slots: its `config.txt` picks `cmdline-a.txt` or `cmdline-b.txt` with a `[boot_partition=N]` filter, and each command line points dm-verity at its own root partition. There is no plain `cmdline.txt`, so if the filter were ever ignored the kernel would stop instead of mounting the other slot's root. `autoboot.txt` is not signed; it only chooses between two signed slots. After an update the new slot is booted once with the firmware's tryboot flag, and the next reboot returns to the committed slot unless the new one passed its health check and was committed (section 11).

## 2. Root filesystem integrity (dm-verity)

The root filesystem is a read-only dm-verity device. A hash tree covers every 4 KiB block, and the root hash sits in the kernel command line (`cmdline-a.txt` and `cmdline-b.txt`) inside the signed `boot.img`, so it is protected by the secure boot chain.

This stops offline tampering: someone who takes out the SD card and plants a backdoor or edits a binary gets caught the moment a changed block is read. To change the root hash they would have to change `boot.img`, which breaks its signature and also changes PCR 8 (section 4).

Implemented with the `dm-verity-img` class from meta-security, `CONFIG_DM_VERITY` and `CONFIG_DM_INIT` (no initramfs needed), and `securepi-bootimg`, which writes the verity table of each slot into its command line.

## 3. Encrypted data partition (LUKS2)

The data partition (`/dev/mmcblk0p6`, mounted at `/run/securedata` with `nosuid,nodev,noexec`) is LUKS2 with AES-XTS. A copy of the SD card only gives ciphertext. The 64-byte key is never stored on disk; it is sealed in the TPM and released at boot (section 4).

Implemented with cryptsetup, `tpm-luks-provision.sh` (one time: wipes the partition, formats it and seals a new key) and `tpm-luks-unlock.sh` (at boot: unseals the key and opens the partition).

## 4. Measured boot and TPM-sealed key

The TPM (Infineon SLB9672 on the GPIO header) makes the data partition open only on a known-good boot.

| Control | What it prevents | Where |
|---|---|---|
| Measured boot into PCR 8 | Linux extends PCR 8 with the firmware's own digest of the verified `boot.img`, the secure boot flags and the EEPROM version. PCR 8 identifies this exact boot. | `tpm-measure-boot.sh` |
| Key sealed to PCR 8 (`fixedtpm\|fixedparent`, no `userwithauth`) | The TPM releases the LUKS key only when PCR 8 has the expected value. A modified image gives a different PCR 8 and the TPM refuses. Without `userwithauth` there is no password path around the policy. Each A/B slot has its own sealed copy (section 11). | `tpm-luks-provision.sh`, `tpm-luks-unlock.sh`, `tpm-luks-slot.sh` |
| TPM reset on every boot (GPIO 24) | A warm reboot does not reset the TPM, so PCR values would carry over and never match. The TPM reset line is pulsed at every boot. | `tpm-reset.sh` |
| Attestation key at `0x81010002` | A restricted ECDSA P-256 signing key under the endorsement key (`0x81010001`, standard ECC template, matches the manufacturer certificate). The TPM only lets it sign data the TPM produced, such as a quote of PCR 8 with a nonce chosen by the verifier. Both keys are kept in the TPM, so the public key a verifier enrolls stays the same across reboots and re-flashes. | `securepi-attest`, `tpm-attest-provision.service` |
| Kernel resource manager `/dev/tpmrm0` | Replaces the `tpm2-abrmd` daemon, so there is one less privileged process. `PACKAGE_EXCLUDE` fails the build if it comes back. | `securepi-image.bb` |

PCR 8 is a plain SHA-256 chain, so the expected value can be computed off-device from the `boot.img` hash before flashing. The device does the same before an update to seal the data key for the new slot (section 11).

**Binding to the board.** The same property helps an attacker who takes the SD card and the TPM: the TPM is a module on the GPIO header, and in another computer it releases its key to anyone who extends the right values into PCR 8. The LUKS passphrase is therefore not the key from the TPM but `HMAC-SHA256(device secret, TPM key)` (`device-secret.sh`). The device secret is the 256-bit device unique private key in the OTP fuses of the SoC. It never leaves the board, and the board only starts software from the signed `boot.img`. A data partition that was provisioned before the secret was written gets the bound passphrase on the next boot, and the keyslot of the TPM's key is removed once no slot needs it any more.

**Current gap:** a board whose device secret was never written (all zero) has no such binding, and the data partition then depends on the TPM only. `tpm-luks-unlock` logs this on every boot. Writing OTP is permanent, so the image does not do it by itself.

A verifier enrolls each device once. `securepi-attest enroll <dir>` exports the manufacturer EK certificate (NV `0x01C0000A`), the EK and the AK. The verifier:

1. checks the EK certificate against the TPM vendor CA (Infineon OPTIGA ECC Root CA 2, pinned by fingerprint) and that it certifies this EK,
2. checks that the AK is `fixedtpm|restricted|sign` and computes its name,
3. runs `tpm2_makecredential` with a random secret for that EK and AK name; only the TPM that holds the EK, with that AK loaded, recovers it (`securepi-attest activate <blob> <out>`),
4. stores the AK as the device's key when the secret comes back.

After that, every check uses a fresh nonce:

```
securepi-attest quote <nonce-hex> <dir>          # on the device
tpm2_checkquote -u ak.pem -m <dir>/quote.msg -s <dir>/quote.sig \
    -f <dir>/quote.pcrs -g sha256 -q <nonce-hex>   # on the verifier
```

`tpm2_checkquote` checks the signature, the nonce and that the PCR values match the signed digest. The verifier then compares PCR 8 with the value expected for the released `boot.img`. It prints the PCR values even when a check fails, so the verifier must check its exit status before using them.

`securepi-attest bind <nonce-hex> <dir>` ties the OP-TEE device identity key (section 10) to a quote. The quote's qualifying data is SHA-256 over the nonce, a newline and the identity public key PEM (`binding.txt`), and the identity key signs the same data. The verifier recomputes the hash from its nonce and the received key, checks the quote with it, then checks the signature. The TPM only sees a hash, so root on a correctly booted device could bind a key of its own: bind once at enrollment and pin the identity key. Re-flashing the data partition creates a new identity key, which needs a new enrollment.

## 5. TPM bus encryption

The TPM talks to the SoC over SPI at a few MHz, and a cheap logic analyzer on the header can record that traffic. This was tested on the device: a TSS trace showed the 64-byte LUKS key in clear text in the `TPM2_Unseal` response.

The fix covers both directions:

- **Unseal:** the session is salted (`tpm2_startauthsession --policy-session -c primary.ctx`). The Pi sends a salt encrypted to the TPM's public key, so both sides derive a session key a sniffer cannot compute. With `--enable-encrypt` the TPM encrypts the unseal response.
- **Provisioning:** a salted decrypt session protects the key on its way into `tpm2_create`. It has to be an HMAC session (`--hmac-session`); a plain `tpm2_startauthsession` creates a trial session, which cannot encrypt.

This stops a passive sniffer.

**Current gap:** the session is salted to a primary key created at every boot, not to a key whose certificate was checked. An active device sitting between the SoC and the TPM could answer in place of the TPM. Salting with the endorsement key at `0x81010001`, which attestation already verifies (section 4), would close this.

## 6. SELinux

The image boots with SELinux in enforcing mode and a targeted policy. Every process, file and socket has a label, and the kernel enforces the policy, so a compromised process is limited to what its domain allows. The custom `securepi` module adds its own domains instead of leaving services in the unconfined `initrc_t`:

| Domain | Service | Section |
|---|---|---|
| `tee_supplicant_t` | OP-TEE helper | 10 |
| `rauc_t` | RAUC update service and its bootloader backend | 11 |
| `securepi_update_t` | Update check | 11 |
| `securepi_alert_t` | Security alerts and heartbeat | 16 |
| `securepi_telemetry_t` | Signed health reports | 18 |
| `securepi_logger_t` | Example service that reads its config and writes its log | |

It also gives device-mapper, login and syslog only the permissions LUKS and boot need. New domains are written in permissive mode, the rules are collected from the AVC log of a full run on the device, and then the domain is enforced.

Permissive mode is not built into the kernel (`CONFIG_SECURITY_SELINUX_DEVELOP=n`), so not even root can switch enforcing off with `setenforce 0`. Loading another policy or changing a boolean is locked as well (`secure_mode_policyload`, `secure_mode_setbool`), because a policy that allows everything would have the same effect. To write new policy rules, build a separate image with `SECUREPI_SELINUX_DEVELOP = "1"` and never use it on a deployed device.

Implemented with the `selinux` distro feature, `DEFAULT_ENFORCING=enforcing`, the SELinux kernel options, `securepi-selinux-policy`, and a policy build step in `securepi-image.bb`. Requirements that are easy to miss (the `map` permission, `fd:use` on inherited descriptors, `filesystem:associate` for tmpfs) are commented in `securepi.te`.

## 7. Kernel hardening

Build-time config in `securepi-hardening.cfg` and runtime settings in `99-securepi.conf`. The build fails if any option in the fragment does not end up in the final kernel config.

| Control | What it prevents |
|---|---|
| `STACKPROTECTOR_STRONG`, `HARDENED_USERCOPY`, `STRICT_KERNEL_RWX`, `STRICT_MODULE_RWX` | Stack smashing, bad copies between user and kernel space, writable and executable kernel memory |
| `RANDOMIZE_BASE`, `randomize_va_space=2` | Exploits that rely on fixed addresses |
| `kptr_restrict=2`, `dmesg_restrict=1`, no `PROC_KCORE` | Leaking kernel addresses |
| `STRICT_DEVMEM`, `IO_STRICT_DEVMEM` | Reading or writing physical memory through `/dev/mem` |
| `DEBUG_FS_ALLOW_NONE`, `KGDB=n`, `MAGIC_SYSRQ=n` | Kernel debugger and SysRq on the reachable UART |
| `MODULE_SIG_FORCE` | Loading a rootkit as a kernel module, also as root |
| Lockdown LSM in integrity mode | Root changing the running kernel in other ways (`/dev/mem`, raw I/O ports, BPF writes to user memory) |
| `KEXEC=n` | Loading a different kernel at runtime and bypassing secure boot |
| `PANIC_ON_OOPS`, `PANIC_TIMEOUT=10`, hardware watchdog (`RuntimeWatchdogSec=15s`) | Running on after a kernel bug left memory in an unknown state, and a crashed or hung device staying down until someone power cycles it |
| Yama with `ptrace_scope=1`, `suid_dumpable=0`, `core_pattern=\|/bin/false` | Reading other processes' memory, secrets in core dumps |
| Network sysctls (`rp_filter`, no redirects or source routing, `syncookies`, no forwarding) | Spoofing, traffic redirection, SYN floods, routing through the device |
| `printk` console level 4 | Firewall and other info messages flooding the serial console (they stay in `dmesg` and the logs) |

Modules are signed with a key created during the kernel build, and the kernel loads no others (`MODULE_SIG_FORCE`). `/proc/config.gz` is not built in.

## 8. Attack surface

| Control | What it prevents |
|---|---|
| Read-only root filesystem plus dm-verity | Writing a backdoor to `/`; a remount gets caught by dm-verity |
| Minimal distro (no X11, Wayland, OpenGL, Vulkan, Bluetooth, 3G, NFC; no `debug-tweaks`) | Less code to exploit, no debug shortcuts in the image |
| No SUID busybox (`BUSYBOX_SPLIT_SUID=0`) | A common local privilege escalation path |
| No separate syslog or klogd daemon: journald takes `/dev/log` and the kernel log itself | Two more daemons that see every log message |
| Root login disabled, console user `securepi` | Logging in as root directly |
| `noexec` on every RAM filesystem a user can write to (`/tmp`, `/var/tmp`, `/dev/shm`, `/run`, `/run/user/<uid>`), next to the read-only root and the `noexec` data partition | Starting a program an attacker copied to the device. Scripts passed to an interpreter (`sh file`, `python3 file`) still run |
| Memory limits: 512 MB per service, half of the RAM and 1024 tasks for all logins of one user. `cgroup_enable=memory` overrides the `cgroup_disable=memory` of the Raspberry Pi device tree | One leaking or attacked service taking the whole device down. `tpm-luks-unlock` has no limit, the LUKS2 key derivation needs up to 1 GiB |
| SUID allowlist: only `sudo`, `unix_chkpwd` and the D-Bus activation helper (message bus group only) keep the SUID bit, and the build fails on any other SUID or SGID file | Privilege escalation through setuid programs the device does not need (`su`, `newgrp`, `mount`, `umount`, `seunshare` had it before) |

There is no default password. The build needs the hash of your own one (`SECUREPI_LOGIN_HASH_FILE`) and stops without it, the `root` account is locked, and `sudo` asks for the password. The root filesystem is signed but not encrypted, so anyone holding the SD card can read the hash and try to guess the password offline. Use a long passphrase.

**Current gaps:** an interactive login still runs as `unconfined_t`, so whoever has the password is unrestricted root. The password cannot be changed on the device, only with a new release.

## 9. Toolchain hardening

Applied to every package through the distro `security` feature:

- `-fstack-protector-strong -D_FORTIFY_SOURCE=2 -Wformat-security -fpic` to catch stack smashing and unsafe libc calls.
- `-Wl,-z,relro,-z,now` (RELRO and BIND_NOW) so the GOT is read-only after startup.

## 10. Trusted execution (OP-TEE)

OP-TEE 4.11 runs as the secure world next to Linux. Keys that live inside a trusted application (TA) are used through commands, never handed out, so a compromised Linux can ask a TA to encrypt or sign but cannot read the key.

```
EL3    TF-A BL31 (armstub)   secure monitor, switches worlds on every SMC
S-EL1  OP-TEE OS             secure RAM 0x1D000000-0x1EFFFFFF
S-EL0  trusted applications
EL1    Linux                 /dev/tee0 for clients, /dev/teepriv0 for tee-supplicant
```

- **Boot:** the Pi 5 has no BL2 stage, so the TF-A BL31 is loaded as the firmware's armstub. The firmware places the kernel image at 0x80000, right after 512 KiB of armstub, so OP-TEE is staged 1 MiB into `kernel_2712.img` after U-Boot, and BL31 copies it to secure RAM. Both files are inside the signed `boot.img` and covered by PCR 8.
- **Linux side:** OP-TEE adds a `nomap` reserved-memory node and its firmware node to the device tree, and the kernel's OP-TEE driver creates `/dev/tee0` and `/dev/teepriv0`.
- **`tee-supplicant`:** OP-TEE cannot reach the filesystem itself, so this Linux helper loads TA files and stores the encrypted secure storage blobs in `/run/securedata/tee` on the LUKS data partition, where they survive a reboot and are wrapped a second time by the TPM-sealed LUKS key. It starts only after the partition is unlocked. It runs in its own SELinux domain (`tee_supplicant_t`, 167 allow rules instead of the 2521 of the unconfined `initrc_t` it would otherwise get) and cannot read `/etc/shadow`, the other data on the LUKS partition, the TPM or the raw SD card.
- **Device identity key:** the `securepi-keystore` TA generates an ECDSA P-256 key pair inside OP-TEE on first use and keeps it in secure storage. Linux gets the public key and signatures (`securepi-keystore pubkey`, `securepi-keystore sign`), never the private key. A full SD card flash wipes the data partition and so creates a new key.
- **Randomness:** OP-TEE's PRNG is seeded from the BCM2712 hardware RNG before any TA runs. The generic seed for this platform is the time since boot, which made the first key after a fresh install the same on every install. If the hardware RNG fails, OP-TEE stops instead of falling back.
- **TA signing:** OP-TEE only loads TAs signed with our own RSA-3072 key (`OPTEE_TA_SIGN_KEY` in `securepi.conf`). Its public half is built into OP-TEE, which is itself inside the signed `boot.img`, and the TA files sit on the dm-verity root, so neither the trusted key nor the TAs can be swapped from Linux. TAs signed with OP-TEE's public development key are refused.
- **FIT check:** U-Boot loads its control DTB with the FIT public key outside the OP-TEE reserved memory, and resets if that load fails instead of booting with hash checks only.

**Current gaps:** the Pi 5 has no TrustZone memory controller, so secure RAM is kept away from Linux by the reserved-memory node only. A kernel exploit could still read it. There is no hardware unique key and no RPMB, so secure storage is encrypted with a fixed key and has no rollback protection. The image still ships the OP-TEE example TAs, which log to the debug UART.

## 11. Updates (RAUC A/B)

The device updates itself without ever overwriting the system it is running from. A bad, tampered or interrupted update cannot leave it unbootable, and an old release cannot be brought back to read the data partition.

### Terms

| Term | Meaning |
|---|---|
| Slot | One complete copy of the system. Slot A is `boot_a` (p2) with `root_a` (p4), slot B is `boot_b` (p3) with `root_b` (p5). See the [SD card layout](#sd-card-layout-ab-slots). |
| Active slot | The slot the device is running from. It is never written during an update. |
| Committed slot | The slot the firmware boots by default, `[all]` in `autoboot.txt`. Only a slot that has booted and passed the health check becomes committed. |
| Bundle | The update file (`.raucb`): a SquashFS image holding the new root filesystem, the new boot partition and a manifest, with a signature appended. |
| Manifest | `manifest.raucm` inside the bundle: compatible string, version, image names and SHA-256 checksums, and the dm-verity root hash of the bundle itself. The signature covers the manifest. |
| Keyring | The CA certificate the device trusts for bundles, `/etc/rauc/securepi-rauc-ca.crt` on the dm-verity root. |
| Tryboot | A one-shot firmware flag: the next reboot uses the `[tryboot]` section of `autoboot.txt` once. The firmware clears the flag, so any later reboot goes back to `[all]`. |
| Commit | Making the new slot the default (`[all]`) after it proved that it works. |

[RAUC](https://rauc.io) 1.15 does the work (layer `meta-rauc`, branch scarthgap). It runs as a D-Bus service (`rauc.service`); the `rauc` command line tool sends it requests. Only root may do that: the D-Bus policy RAUC ships lets every local user install bundles and switch slots, so the build replaces it. The Pi 5 firmware has no bootloader environment RAUC knows about, so the slot switching is a small custom backend that edits `autoboot.txt` and sets the tryboot flag.

### How an update runs

```
 running slot A (committed)                         slot B (inactive)
 ------------------------------------------------   -----------------------------
 rauc install update.raucb (update check or operator)
  1. check the signature against the keyring
  2. mount the bundle through dm-verity
  3. compatible == securepi-raspberrypi5 ?
  4. pre-install handler: version >= running ?
  5. write rootfs.img and boot-slot.vfat     ---->  root_b (p5), boot_b (p3)
  6. backend set-primary B:
       predict PCR 8 of B, seal the data key for B
       autoboot.txt [tryboot] = B, set the tryboot flag
 reboot (by the update check or the operator, RAUC never reboots on its own)
                                                    7. firmware: tryboot -> boot_b
                                                    8. secure boot checks boot.img, dm-verity root_b
                                                    9. PCR 8 measured, data key for B unsealed
                                                   10. securepi-boot-check passes
                                                   11. rauc-mark-good -> backend set-state B good:
                                                         autoboot.txt [all] = B
                                                         data key copy of A deleted
```

If any of steps 1 to 6 fails, nothing points at slot B and the device keeps running A. If any of steps 7 to 10 fails, slot B is never committed and the next reboot returns to A.

### What gets checked, and where

| Check | When | What it stops | Code |
|---|---|---|---|
| Bundle signature (CMS) against the CA in the keyring | Before anything else | Bundles not made by the owner | `rauc/files/system.conf` (`[keyring]`), `rauc-conf.bbappend` |
| Signer certificate has the Code Signing purpose (`check-purpose=codesign`) | With the signature | A certificate from the same CA issued for something else (for example TLS) signing updates | `system.conf` |
| Only verity bundles (`bundle-formats=-plain`) | With the signature | The older plain format, which is checked only once before install | `system.conf` |
| dm-verity over the bundle payload, root hash from the signed manifest | Every block, while it is read | A bundle changed after signing; the read fails with an I/O error | RAUC, kernel `DM_VERITY`, `SQUASHFS`, `BLK_DEV_LOOP` |
| Compatible string | Before install | A bundle for another product | `system.conf`, `securepi-bundle.bb` |
| Version not older than the running one | Pre-install handler, before any slot is touched | Installing an older, genuinely signed release with known bugs | `securepi-update/files/rauc-version-check.sh` |
| Security version not below the rollback floor in the TPM | Pre-install handler, and the health check on every boot | Installing, or booting into, a release older than the newest security fix this device ever ran, whatever is running now | `rauc-version-check.sh`, `securepi-rollback-floor.sh`, `securepi-boot-check.sh` |
| PCR 8 prediction checked against the current boot | `set-primary`, before the slot is armed | Sealing the data key to a wrong value | `tpm-luks/files/tpm-luks-slot.sh` |
| Secure boot of the new `boot.img` and dm-verity of the new root | Every boot of the new slot | A slot that was written but corrupted | Firmware, U-Boot, kernel (sections 1 and 2) |
| Health check (`securepi-boot-check`) | Before `boot-complete.target` on every boot | Committing a slot that boots but does not work | `securepi-update/files/securepi-boot-check.sh` |
| Commit only the slot that is booted | `set-state good` | Committing a slot that never ran | `securepi-update/files/rauc-autoboot.sh` |

The health check requires `tpm-reset`, `tpm-measure-boot`, `tpm-luks-unlock`, `tpm-attest-provision` and `tee-supplicant@teepriv0` to be active, SELinux to be enforcing, the root filesystem to be read-only, `/run/securedata` to be mounted, the security version not to be below the rollback floor, and `rauc status` to work. The last one tests the updater itself: a release whose RAUC service cannot answer, for example because of a mistake in its SELinux policy, could never be updated again, so it must not become the committed slot. It is `RequiredBy=boot-complete.target`, and RAUC's `rauc-mark-good.service` runs after that target, so a failed check means the slot is never marked good.

### Rollback

Rollback is not an extra step that has to run. The default is always the committed slot, and a new slot only replaces it after it proved itself.

| What goes wrong | What happens | Tested |
|---|---|---|
| Bundle is tampered, signed with another key or older than the running version | Install stops. If it stopped while writing, slot B is half written, but nothing points at it | Yes |
| Power cut while slot B is written | The device boots the committed slot A, the half-written slot B is overwritten by the next install | Yes, cut at 48 % |
| Slot B boots but the health check fails (for example the data partition does not unlock) | The check sees the tryboot flag and reboots at once (about 10 s after power on), the firmware boots A, `rauc status` shows B as bad | Yes |
| Kernel panic or oops on the trial boot | `PANIC_ON_OOPS` turns an oops into a panic, `PANIC_TIMEOUT=10` reboots 10 s later, the firmware boots A | Settings checked, no crash forced |
| PID 1 hangs on the trial boot | systemd stops petting the hardware watchdog (`RuntimeWatchdogSec=15s`), the board resets, the firmware boots A | Watchdog checked active, no hang forced |
| Trial boot stalls without a crash (a service waits forever before the health check) | `securepi-trial-timeout.timer` starts at power on, before anything that could stall. After 5 minutes a trial boot that has not reached `boot-complete.target` is rebooted, and the firmware boots A | Yes, rebooted at 302 s |
| New release whose updater does not work | The health check runs `rauc status`, fails, and the trial boot reboots | Check runs on every boot |
| `autoboot.txt` edited to force an old slot | The old, still signed release boots, but its copy of the data key was deleted at commit, so the data partition stays locked | Yes |

On the committed slot a failed health check only reports and does not reboot: there is no better slot to go to, and a reboot loop would hide the problem.

### Rollback floor

The version check compares with the running release. That is not enough on its own: a device forced to boot an older slot would then accept anything newer than that old slot. The TPM therefore keeps a rollback floor.

Every release has a **security version** (`SECUREPI_SECURITY_VERSION` in `securepi.conf`, a whole number from 1 to 63), shipped in `/etc/os-release` and in the bundle manifest (`[meta.securepi] security-version=`). It is not the release number: raise it only in a release that fixes a security problem, to retire every older release for good. Feature and bug fix releases keep it.

| Release | `DISTRO_VERSION` | `SECUREPI_SECURITY_VERSION` |
|---|---|---|
| New feature | 1.4 to 1.5 | stays 1 |
| Fixes a vulnerability in 1.5 | 1.5 to 1.6 | 1 to 2: no device that ran 1.6 accepts 1.5 or older again |

The floor is a TPM NV bit field at `0x01500020`. Security version N sets bit N-1, and the floor is the highest bit set. The TPM only allows setting bits in such an index, never clearing them (an overwrite with zeros fails with `inconsistent attributes`), so the floor only goes up, and flashing the SD card does not change it. Every good boot raises it to the running release's security version (`securepi-rollback-floor raise`, from the backend's `set-state good`). A bundle below the floor is refused before install, and a release below the floor fails the health check.

**Current gaps:** the owner hierarchy has no password, so root on the device can delete and recreate the index and reset the floor, and clearing the TPM erases it. An owner password or an index that only the platform hierarchy can delete would close this. The floor is not part of the data key's policy yet; binding them (`PolicyNV`) would let the TPM itself refuse the key to an old release.

### The data key and A/B slots

The LUKS key is sealed to PCR 8 (section 4), and PCR 8 covers `boot.img`. A new release has a new root hash in its command line, so a new `boot.img` and a new PCR 8, and the old sealed key would not open the data partition on the new slot. Each slot therefore has its own sealed copy of the same LUKS key:

| Slot | TPM NV index (public, private) |
|---|---|
| A | `0x01500010`, `0x01500011` |
| B | `0x01500012`, `0x01500013` |

`tpm-luks-unlock` reads the booted partition from `/proc/device-tree/chosen/bootloader/partition` (2 is A, 3 is B) and unseals that slot's copy. `tpm-luks-provision` seals for the running slot and deletes both old copies.

During an update, `tpm-luks-slot seal B` runs from the backend before slot B is armed:

1. PCR 8 is a SHA-256 chain over three values. Only the first one changes with an update:
   ```
   PCR8 = SHA256( SHA256( SHA256( 0^32 || SHA256(boot.img) ) || SHA256(signed) ) || SHA256(version) )
   ```
   `signed` and `version` are the secure boot flags and EEPROM version from `/proc/device-tree/chosen/bootloader`.
2. Self-check: the same formula applied to the running slot's `boot.img` must give the current PCR 8, or nothing is sealed and the install fails.
3. The tool hashes the new `boot.img` on the target boot partition and computes the PCR 8 that slot will have.
4. It unseals the key with the running slot's copy (salted, encrypted session), builds a PCR policy for the predicted value (`tpm2_policypcr -f`) and seals a new copy for the target slot (salted decrypt session, `fixedtpm|fixedparent`, no `userwithauth`).

At commit, `tpm-luks-slot drop A` deletes the old slot's copy. The old release still boots if someone forces it, but the TPM has nothing to unseal for it.

The verifier in remote attestation (section 4) needs the expected PCR 8 of every release it accepts. It can be computed with the formula above from the `boot.img` in the bundle.

### Building a bundle

A build makes both the SD card image and the bundle; `kas.yml` lists `securepi-image` and `securepi-bundle` as targets.

1. Raise `DISTRO_VERSION` in `conf/distro/securepi.conf`. The bundle version is taken from it (`RAUC_BUNDLE_VERSION`), and so is `VERSION_ID` in `/etc/os-release`, which the downgrade check reads on the device. Versions are dotted numbers compared field by field, so `1.10` is newer than `1.9`. Raise `SECUREPI_SECURITY_VERSION` as well only if the release fixes a security problem (see [Rollback floor](#rollback-floor)).
2. Make sure the signing key is on the build host (see [Signing keys](#signing-keys)).
3. Build:
   ```bash
   kas build kas.yml:login.yml
   ls build/tmp/deploy/images/raspberrypi5/securepi-bundle-raspberrypi5.raucb
   ```

The `securepi-bundle` recipe (`inherit bundle` from meta-rauc) puts two images in the bundle:

| Image in the bundle | Built by | Written to |
|---|---|---|
| `rootfs.img` | `securepi-image`, the ext4 root filesystem followed by its dm-verity hash tree | `root_a` or `root_b`, raw |
| `boot-slot.vfat` | `securepi-bootimg`, a FAT image holding `boot.img` and `boot.sig` | `boot_a` or `boot_b`, raw |

meta-rauc's bundle class signs the manifest with `RAUC_KEY_FILE` and `RAUC_CERT_FILE` and builds the dm-verity hash tree of the bundle.

### Updating only `boot.img` or only the root filesystem

A bundle always carries both, and this is on purpose:

- **Root filesystem only is not possible.** The dm-verity root hash of the root filesystem is written into `cmdline-a.txt` and `cmdline-b.txt` inside `boot.img`. Any change to the root filesystem changes that hash, so `boot.img` has to be rebuilt and signed again.
- **`boot.img` only would be unsafe.** A kernel update also changes the modules in `/lib/modules` on the root filesystem. Even when only `config.txt` or U-Boot changes, the target slot's root partition holds whatever release was installed there before, possibly a half-written one, and the new `boot.img` expects the root hash of the current release.
- **The two halves of a slot belong together.** In `system.conf` the boot partition is a child of its root partition (`parent=rootfs.0`), so RAUC installs them as one group and never mixes slots.

Smaller downloads are possible with RAUC's adaptive updates (block hash index), which reuse blocks the device already has. They are not enabled.

### Getting the bundle to the device

The device pulls updates; nothing is pushed to it. By default it runs no inbound network service (SSH is optional, section 13), so there is nothing a server could push to. `rauc.service` does not look for updates either: it only waits for D-Bus requests. The update check does the looking:

| What | Behavior |
|---|---|
| When | 1 minute after boot, then every 30 minutes (`securepi-update-check.timer`). Rebooting the device is the way to make it check right away. |
| Where | `UPDATE_URL` in `/etc/securepi/update.conf`. Empty by default, which turns the checks off. Set it in your own layer with a `securepi-update` bbappend that ships its own `update.conf`. |
| Server layout | `UPDATE_URL/version` holds the newest release (for example `1.6`), `UPDATE_URL/securepi-<version>.raucb` is its bundle |
| Newer release found | `rauc install` streams it, then the device reboots into the trial boot |
| Same or older release, server down | Nothing happens until the next check |
| During a trial boot | No check until the slot is committed (or rolled back). After the commit the checks go on as usual, no reboot needed |
| Release that failed | Remembered in `/run/securedata/update/attempted` (data partition, survives reboots). A release refused by RAUC or rolled back after its trial boot is not tried again until the server has a newer one, so a bad release does not make the device reboot every 30 minutes. |

The server is not trusted. The version file only decides whether an install is attempted: the signature, the downgrade check and the rollback floor are enforced on the device. A server that lies can at most make the device try a bundle it will refuse, or hold back an update. A fleet would add a random delay to the timer (`RandomizedDelaySec`), so devices do not all download at once, and use HTTPS.

By hand on the console:

```bash
# as root
rauc info update.raucb                   # signer, compatible, version, images
rauc install update.raucb                # from a local file
rauc install https://server/update.raucb # or streamed from a web server
reboot                                   # boots the new slot once
rauc status                              # booted, committed (Activated), good or bad
journalctl -u securepi-update-check      # what the update check did
```

Streaming downloads only the blocks it reads, through RAUC's NBD helper (it runs as `nobody`), and checks every block with dm-verity, so the bundle never has to fit in RAM or on disk. The web server must support HTTP range requests (nginx and Apache do, `python3 -m http.server` does not). The signature is what makes a bundle trusted, not the server; HTTPS still keeps the update private. The device needs a network connection, which the image does not configure by default.

For a managed fleet (rollout groups, reports of which device runs what) `rauc-hawkbit-updater` with an Eclipse hawkBit server replaces the update check.

### Keys

| Key | Where it lives | Used for |
|---|---|---|
| RAUC CA private key (`securepi-rauc-ca.key`) | Offline, not needed by the build | Issuing bundle signing certificates. Nothing else. |
| RAUC CA certificate (`securepi-rauc-ca.crt`) | `keys/rauc-signing/`, built into the image as `/etc/rauc/securepi-rauc-ca.crt` | The device's trust anchor for bundles. It sits on the dm-verity root, so it cannot be swapped on the device. |
| Bundle signing key (`securepi-rauc-key.key`) | Build host only, git-ignored | Signing the manifest of every bundle |
| Bundle signing certificate (`securepi-rauc-key.crt`) | `keys/rauc-signing/`, embedded in every bundle's signature | Letting the device build the chain signer, then CA |
| Bootloader and FIT keys | See [Signing keys](#signing-keys) | `boot.img` in the bundle is already signed. RAUC does not check it, the firmware does on the next boot. |

How the device checks a bundle: RAUC reads the CMS signature at the end of the file and verifies it over the manifest with the signer certificate. It builds the chain to the CA in the keyring, checks that the signer has the Code Signing purpose, and checks validity dates against the device clock. Only then does it trust the manifest. The manifest gives the compatible string, the version and the dm-verity root hash, and that root hash protects every byte of the payload.

All keys are ECDSA P-256. The CA certificate is valid for 10 years, the signing certificate for 5. A new signing certificate from the same CA needs no change on the device. If the signing key leaks, issue a new one and ship an update that brings the new trust settings, signed while the old key is still trusted. The CA key itself should never be on a networked machine.

### Implementation

| File (under `yocto/layers/meta-securepi/`) | Role |
|---|---|
| `recipes-core/rauc/files/system.conf` | Slots, keyring, purpose check, verity-only, handlers |
| `recipes-core/rauc/rauc-conf.bbappend` | Installs `system.conf` and the CA certificate |
| `recipes-core/bundles/securepi-bundle.bb` | The bundle: images, version, signing key |
| `recipes-core/securepi-update/files/rauc-autoboot.sh` | Bootloader backend. `get-primary`, `get-current`, `get-state` read `autoboot.txt` and the booted partition; `set-primary` seals the data key and arms tryboot (`vcmailbox 0x00038064 4 0 1`); `set-state good` commits and deletes the old key. `autoboot.txt` is rewritten in place (`dd conv=notrunc,fsync`), always the same 64 bytes. |
| `recipes-core/securepi-update/files/rauc-version-check.sh` | Pre-install handler: reads `version=` and `security-version=` from the mounted bundle's `manifest.raucm` (`RAUC_BUNDLE_MOUNT_POINT`; RAUC sets `RAUC_MF_VERSION` only for bundle hooks), compares them with `VERSION_ID` and with the rollback floor |
| `recipes-core/securepi-update/files/securepi-rollback-floor.sh` | `get` and `raise` for the rollback floor in TPM NV `0x01500020` |
| `recipes-core/securepi-update/files/securepi-trial-timeout.*` | Reboots a trial boot that has not completed 5 minutes after power on |
| `recipes-core/securepi-update/files/securepi-update-check.*`, `update.conf` | Pull update check at boot and every 30 minutes, installs a newer release and reboots |
| `recipes-core/os-release/os-release.bbappend`, `securepi-bundle.bb` (`RAUC_META_SECTIONS`) | Security version in `/etc/os-release` and in the bundle manifest |
| `recipes-core/securepi-update/files/securepi-boot-check.sh` and `.service` | Health check that gates `boot-complete.target` (including the rollback floor and `rauc status`), reboots out of a failed trial boot |
| `recipes-core/systemd/files/10-securepi-watchdog.conf` | systemd pets the BCM2835 hardware watchdog (15 s) |
| `recipes-security/tpm-luks/files/tpm-luks-common.sh` | Slot detection and the NV index of each slot's key |
| `recipes-security/tpm-luks/files/tpm-luks-slot.sh` | `seal` (PCR 8 prediction, self-check, sealing) and `drop` |
| `recipes-bsp/securepi-bootimg/securepi-bootimg_1.0.bb` | Writes `cmdline-a.txt` and `cmdline-b.txt` (dm-verity on p4 or p5, `rauc.slot=A` or `B`), the `[boot_partition=N]` filters in `config.txt`, `boot-slot.vfat` and `autoboot.txt` |
| `wic/securepi.wks.in` | GPT layout with both slots |
| `recipes-kernel/linux/files/securepi-hardening.cfg` | `SQUASHFS`, `SQUASHFS_XZ` and `BLK_DEV_LOOP` for bundles, `PANIC_ON_OOPS` and `PANIC_TIMEOUT=10` |
| `recipes-security/selinux-policy/files/securepi.te`, `securepi.fc` | The `rauc_t` and `securepi_update_t` domains, and the `rauc_exec_t`, `rauc_runtime_t`, `rauc_tmp_t`, `vcio_device_t`, `securepi_update_exec_t` and `securepi_update_state_t` labels |

### SELinux domain

The RAUC service, the backend and the tools it starts run in their own domain, `rauc_t`, instead of the unconfined `initrc_t`. RAUC parses bundles and talks HTTP, so a bug in it must not reach the rest of the system. The rules were collected from the AVC log of a full update cycle (streamed install, trial boot, commit) with the domain in permissive mode, then enforced. A full update under enforcing logged no denials.

| `rauc_t` may | `rauc_t` may not |
|---|---|
| Own `de.pengutronix.rauc` on D-Bus and answer the `rauc` tool | Read `/etc/shadow`, the files on the data partition or other services' data |
| Read bundles through loop, NBD and dm-verity devices (`fixed_disk_raw_read`), fetch them over HTTP | Write raw disks other than the SD card (refpolicy `neverallow`) |
| Write the SD card partitions, mount FAT boot partitions and bundles | Use character devices other than the TPM, `/dev/vcio`, `/dev/urandom` and the device-mapper control node. `/dev/vcio` (the firmware mailbox) has its own `vcio_device_t` label instead of the generic `device_t` |
| Use the TPM and `/dev/vcio` | Write outside its own `/run/rauc` (`rauc_runtime_t`) and `/tmp` files (`rauc_tmp_t`) |

By design it can still write the data partition (it shares the SD card's `removable_device_t` label) and unseal the data key, which it needs to seal the key for a new slot.

The update check runs in `securepi_update_t`, collected the same way. It parses what the update server sends, so it may only reach HTTP ports, talk to RAUC, systemd-logind and the journal, read its configuration and write its own state directory (`securepi_update_state_t`). Installing and checking the bundle stays in `rauc_t`.

**Current gap:** `autoboot.txt` on p1 is not signed. It can only choose between two signed slots, and an old slot has no data key after a commit and, if it is a release with the floor check, fails its health check, but someone with the SD card can still boot it.

## 12. Network firewall (nftables)

The device drops every packet by default, in both directions, and only lets through what a named service needs. There is no inbound service to reach, and a compromised process cannot open a port, scan the network or phone home.

### Ruleset

`/etc/nftables.conf` holds a single `inet` table. Each base chain has a `drop` policy:

| Chain | Accepts | Everything else |
|---|---|---|
| `input` | Loopback, replies to connections the device started (`ct state established,related`), IPv6 neighbour and router discovery with hop limit 255, DHCP and DHCPv6 replies, inbound services added by other layers (`input_extra`, for example SSH) | Broadcast and multicast dropped silently, the rest logged as `nft-drop-in` |
| `forward` | Nothing, the device is not a router | Dropped |
| `output` | Neighbour discovery, and new connections from allowed services only (table below) | Logged as `nft-drop-out` |

Log lines are rate limited. Packets that conntrack cannot match (`ct state invalid`) are dropped without a log line and counted, so `nft list ruleset` shows how many there were.

### Egress tied to services

Outbound access belongs to a service, not to a user or an address. systemd places each service in its own control group (cgroup). The firewall keeps a named set per permission, and a drop-in on each allowed unit (`NFTSet=cgroup:inet:securepi:<set>`) adds the service's cgroup to that set while it runs. The output rules match on the cgroup of the socket, so a process outside those services, for example a login shell or an exploited daemon, has no network access.

| Service | Allowed out | Name lookups |
|---|---|---|
| `systemd-networkd` | DHCP (UDP 67, 547) | No |
| `systemd-resolved` | DNS (TCP and UDP 53), to nameservers on the local network only | Is the resolver |
| `systemd-timesyncd` | NTP (UDP 123) | Yes |
| `rauc`, `securepi-update-check` | HTTP and HTTPS (TCP 80, 443) | Yes |

### Name resolution

All lookups go through the `systemd-resolved` stub at `127.0.0.53` (`RESOLV_CONF = "stub-resolv"`), and only the resolver may send packets to a nameserver, so a process cannot pick a nameserver of its own.

The stub is also a way out: the resolver forwards any name it is asked for, so data can leave encoded in query names (DNS tunnelling). Lookups over `127.0.0.53` are therefore limited to the services in the `dns_clients` set, and any other process is dropped and logged. The resolver's local socket and D-Bus interface do not pass through the firewall. There SELinux decides, and none of the device's confined service domains may use them.

The resolver only reaches nameservers on private or link-local addresses (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `fc00::/7`, `fe80::/10`), so a process that joins its cgroup cannot reach a server on the internet. The public fallback servers are turned off (`FallbackDNS=`) because the firewall would drop them anyway.

DNSSEC validation is off (`DNSSEC=no`). systemd is built with gcrypt for journal sealing, which gives the resolver DNSSEC support as well, and home routers often forward answers without the proofs DNSSEC needs for unsigned domains: in `allow-downgrade` mode every lookup of such a name failed. The connections that follow a lookup are protected by TLS certificate checks, SSH host keys and signed update bundles.

### Network configuration

Router advertisements and DHCPv6 replies are not authenticated: any machine on the link can send them, and a single forged router advertisement used to be enough to add a DNS server (see the penetration test below). The wired network therefore takes DNS servers from DHCPv4 only (`UseDNS=no` for router advertisements and DHCPv6, in a drop-in for `80-wired.network`).

IPv6 addresses are generated from a secret (RFC 7217, `stable-privacy` and `prefixstable`) instead of the MAC address, so they do not identify the board or follow it across networks. The machine ID that keys them is created at boot on the read-only root, so the addresses also change on every boot.

### Boot order and other layers

The firewall loads before any network interface comes up (`Before=network-pre.target`). The boot health check that gates an A/B commit requires it to be active, so a release whose ruleset fails to load is never committed and a trial boot of it falls back to the old slot.

Other layers add rules through `/etc/nftables.d/*.nft`: a set of their own, rules in the `input_extra` and `output_extra` chains, and their services added to `dns_clients` when they need name lookups.

**Current gaps:**

- Changing the ruleset needs `CAP_NET_ADMIN`, which unconfined root on the serial console still has, so root can run `nft flush ruleset`.
- Root can move a shell into an allowed service's cgroup and use its permission. DNS then only reaches nameservers on the local network, but NTP and update traffic still go to any address. Root can also tunnel data through the resolver's D-Bus interface.
- Root needs the password of the `securepi` user (section 8). Closing both for someone who has it means confining the interactive shell.
- An allowed service can still encode data in its own DNS queries, and the router forwards them. Limiting that needs query monitoring.
- DHCPv4 is not authenticated either: a rogue DHCP server that answers before the real one can still set the DNS server. TLS certificate checks, the SSH host key and signed update bundles are not affected by forged DNS answers, only availability is.
- Log lines are rate limited for the whole ruleset (10 per minute), so during a port scan most drops are not logged.

## 13. Remote access (optional SSH)

The image has no SSH unless it is built with `SECUREPI_SSH = "1"`. Then it runs OpenSSH with a configuration that replaces the stock one completely (`recipes-connectivity/openssh`), so no default is left over.

| Control | What it prevents |
|---|---|
| Public keys only (`AuthenticationMethods publickey`, no password or keyboard-interactive login) | Guessing the console password over the network |
| Keys from `/etc/ssh/authorized_keys/%u` on the read-only root, set at build time (`SECUREPI_SSH_AUTHORIZED_KEYS`) | A session adding a key of its own to come back later |
| `AllowUsers securepi`, `PermitRootLogin no`, `MaxAuthTries 3`, `LoginGraceTime 20` | Logging in as root or as another user, slow guessing on one connection |
| `DisableForwarding yes`, `PermitTunnel no`, no `sftp` subsystem | Using the device as a jump host or proxy, reaching services that only listen on loopback |
| ed25519 keys, sntrup761 or curve25519 key exchange, ChaCha20-Poly1305 or AES-GCM | Downgrades to old algorithms, recorded sessions decrypted later with a quantum computer |
| One ed25519 host key on the LUKS data partition (`/run/securedata/ssh`), created after the partition is unlocked | A new host key on every boot, which trains users to accept the man-in-the-middle warning; copying the host key from a removed SD card |
| Firewall: port 22 from private and link-local addresses only, at most 4 new connections per minute per address (`input_extra`) | Reaching SSH from outside the local network, fast guessing from one address |
| SELinux: `sshd_t` may write to the system log, its own type for the key directory | Failed logins leaving no trace (sshd could not log before) |
| `LogLevel VERBOSE` | Logins without a record of which key was used |

The stock read-only-rootfs setup keeps host keys in `/var/run/ssh`, a RAM disk, so they change on every boot. With `SECUREPI_SSH = "1"`, `sshdgenkeys.service` waits for `tpm-luks-unlock.service` and creates the key in the data partition. If the partition is not unlocked, SSH does not start, rather than falling back to a throwaway key. The key survives reboots and A/B updates, and is replaced only when the data partition is provisioned again.

SSH log messages go to the journal like everything else (`journalctl -t sshd`).

**Current gaps:**

- An SSH login lands in `unconfined_t`, like the serial console (the `ssh_sysadm_login` boolean is set when SSH is enabled). An authorized key alone does not give root, `sudo` asks for the password. Confining the interactive shell, listed under the firewall gaps above, applies to SSH as well.
- The rate limit counts per source address. Guessing is pointless without passwords, but many addresses on the local network can still open many connections.

## 14. Logging

All logs go to one place, the systemd journal. There is no separate syslog daemon: messages sent to `/dev/log` (sshd, `logger`, other daemons) and the kernel log are stored in the journal directly.

| Control | What it prevents |
|---|---|
| Journal on the LUKS data partition (`/run/securedata/journal`), bind-mounted on `/var/log/journal` by `securepi-journal.service` once the partition is unlocked | Traces of an intrusion or a crash disappearing on the next reboot, logs read from a removed SD card |
| The part of the boot before the unlock is kept in RAM and moved over | Losing the early boot |
| One machine ID per device, kept on the data partition and given to journald after the unlock | Every boot in its own journal directory outside the size limit, and the sealing key not loading (it is tied to the machine ID) |
| `SystemMaxUse=128M`, oldest entries removed first | A log flood filling the data partition |
| Audit records that systemd itself causes with every service start (start, stop, firewall set, BPF load) are not recorded. The same records from any other process are | Routine entries of services that run every minute pushing out older entries within hours |
| Forward Secure Sealing (`Seal=yes`, systemd built with `gcrypt`): the sealing key on the device moves forward every 15 minutes and the old one is erased | Changing entries sealed before a compromise without `journalctl --verify` noticing |
| One journal file for all users (`SplitMode=none`) and a new file on every boot | False alarms: systemd shares the sealing key between open files and seals a period twice when it continues a closed file, and both break the verification of an untouched journal |

The read-only root has no machine ID, so systemd generates a random one at every boot. The journal directory and the sealing key depend on it, so `securepi-journal.service` creates one per device on the data partition, bind-mounts it on `/etc/machine-id` and restarts journald with it.

The sealing key pair is created on the first boot that unlocks the data partition. The verification key is printed once, on the console only, and is never written to the journal: whoever holds it can forge seals, so it is kept off the device. To check the journal, on the device or on a copy of the journal files elsewhere:

```bash
journalctl --verify --verify-key=<verification key>
```

**Current gaps:**

- Root on the device can still delete the journal, or the whole data partition. Sealing only shows that sealed entries were changed. Copying every entry off the device as it is written (remote logging, section 15) is what makes deleting pointless.
- `journalctl --verify` can fail for the file journald is writing at that moment. Run `journalctl --rotate` first. It also fails for a file that was closed and continued, for example after `systemctl restart systemd-journald` by hand.
- Entries from the part of the boot before the data partition is unlocked are not sealed.
- Services started before the unlock keep the random machine ID of that boot.

## 15. Remote logging (optional)

With `SECUREPI_LOG_UPLOAD = "1"` the device sends every journal entry to a log server as it is written (`systemd-journal-upload` to `systemd-journal-remote`), over TLS 1.3 with a client certificate. Root on the device can still delete the local journal, but by then the entries are on the server.

### The device's TLS key

The client key belongs to `securepi-tls-identity`, which the health reports (section 18) use as well. It is an ECDSA P-256 key created inside the TPM (`fixedTPM`, `fixedParent`, `sensitiveDataOrigin`, signing only). It never exists outside the TPM: OpenSSL signs the TLS handshake through the `tpm2` provider (tpm2-openssl 1.3.0, which keeps TPM keys non-exportable and leaves hashing to the default provider; the 1.1.1 in meta-tpm runs this TPM, which has three transient object slots, out of memory during a handshake).

| What | Where |
|---|---|
| Storage root key the TLS key is created under | Persistent handle `0x81000001` |
| Public part, TPM-encrypted private part, certificate | TPM NV indices `0x01500030` to `0x01500032` |
| Key file and certificate for the services | Written to `/run/securepi-tls` at boot (`securepi-tls-identity start`), readable by the group `securepi-tls`; the key file is useless without this TPM |
| Upload position | `/run/securedata/log-upload` (data partition), so an upload interrupted by a reboot or an outage resumes where it stopped |

Because everything lives in the TPM, the device is enrolled once. A re-flash or a re-provisioned data partition keeps the identity; only a TPM clear removes it.

### Enrollment

The device CA signs a device certificate only for a key that provably lives in the device's TPM:

1. On the device, `securepi-tls-identity request <nonce> <dir>` creates the key if there is none and has the TPM certify it with the pinned attestation key (`TPM2_Certify`, see section 4). It writes a certificate request that carries the enrollment's nonce as its challenge password and is signed with the TPM key.
2. Off the device, the enrollment checks the attestation key's signature over the certification, that the certified name is the name of this key, that the key's attributes make it non-exportable and TPM-generated, that the request carries the same public key and the fresh nonce, and only then signs the request with the device CA.
3. `securepi-tls-identity install-cert <cert>` stores the certificate in the TPM. After a restart of `securepi-tls-identity.service` the services that need it can start.

A device that is not enrolled boots normally: `securepi-tls-identity` reports that there is no certificate and the services that need it do not start.

### Upload service and firewall

`systemd-journal-upload` runs as its own user with the stock sandbox, plus access to the TPM device and nothing else from `/dev` (`DevicePolicy=closed`, `DeviceAllow=/dev/tpmrm0`). It is the only process allowed to reach the log server port (TCP 19532, cgroup set `log_uploaders`). When the server cannot be reached it retries about once a minute and keeps its position.

### Log server

The server needs a TLS terminator that requires client certificates from the device CA. `systemd-journal-remote` as built by some distributions cannot check client certificates (`--trust=` is "not available") and accepts any client, so the reference setup puts nginx in front of it (`ssl_verify_client on`, TLS 1.3, only `POST /upload`) and lets `systemd-journal-remote` listen on localhost only. nginx logs the certificate subject of every upload.

**Current gaps:**

- The local journal is the only buffer. If the server stays unreachable longer than the journal's size limit lasts (128 MB on a data partition of about 220 MB), the oldest entries that were not uploaded yet are lost on both sides. Nothing raises an alert when uploads stop.
- Behind the TLS terminator all devices arrive from one address, so the server keeps one journal file for them; the certificate subject is in the terminator's log.
- The device trusts the server certificate's chain to the configured CA, not a pinned server key.
- The custom SELinux policy has no domain for `systemd-journal-upload`, only its systemd sandbox and the firewall limit it.

## 16. Security alerts (optional)

With `SECUREPI_ALERT = "1"` the device tells someone when something looks wrong, instead of only writing it to the journal. Every 5 minutes `securepi-alert` reads the journal entries written since its last run and sends one summary as an HTTPS POST to `SECUREPI_ALERT_URL`, for example an [ntfy](https://ntfy.sh) topic. When nothing was found, nothing is sent.

| Watched | Example line in the alert |
|---|---|
| Failed SSH logins (unknown user, rejected password or key), with the source addresses | `3 failed SSH logins from 192.168.1.50 (3)` |
| SELinux denials, with the most frequent program, permission and object class | `wpa_supplicant: sendto on unix_dgram_socket (1)` |
| Services that failed | `service failed: demo-crash.service (exit-code)` |
| Failed or refused updates (RAUC, update check, trial boot) | `update: install of 2.1 failed, not trying it again` |
| Data partition not mounted, or fuller than `ALERT_DISK_PERCENT` (85) | `data partition 86% full` |
| Every message of the services in `ALERT_IDENTIFIERS` | for services that only log when something is wrong |

### Bookmark

The position in the journal (a journalctl cursor) is kept on the data partition, so a reboot does not skip what happened just before it. It only moves on once the alert was delivered: while the server cannot be reached, the next run sends everything since the last delivered alert. Without a bookmark (first run) the check covers the current boot.

### Heartbeat

Alerts alone cannot report a device that is switched off, offline or whose alert service was stopped: nothing arrives, and that looks the same as a quiet day. With `SECUREPI_HEARTBEAT_URL` set, the alert check also calls that URL, a dead man's switch such as [healthchecks.io](https://healthchecks.io), and the watcher raises the alarm when the calls stop.

| Call | When |
|---|---|
| `HEARTBEAT_URL` | After a run that did its job, at most once every `HEARTBEAT_MINUTES` (60) |
| `HEARTBEAT_URL/fail` | At once, when an alert could not be delivered. The next good run reports the recovery at once |

The heartbeat comes from the alert check itself, not from a separate service, so stopping the check also stops the heartbeat. Set the watcher's period to `HEARTBEAT_MINUTES` and its grace time to cover a reboot and short network outages (with 60 minutes, a period of 1 hour and a grace time of 1 hour: a silent device is reported after at most 2 hours).

### Confinement

| Control | What it prevents |
|---|---|
| Own system user, only extra access the `systemd-journal` group, no capabilities, systemd sandbox | A flaw in the parsing becoming root |
| Own SELinux domain `securepi_alert_t`: journal files, the shell tools, `curl`, its bookmark, name lookups and HTTPS. It cannot list the data partition | A compromised alert service reading the other services' data |
| Firewall set `alert_senders`: TCP 443 only, name lookups through the resolver stub | Using the alert service to reach anything else |
| `curl` with the system CA certificates, `--proto =https`. BusyBox `wget` is not used: its TLS accepts self-signed, expired and wrong-host certificates | Alerts sent in clear text, read or dropped by a server that only pretends to be the alert server |
| At most one alert per run, at most 3500 bytes. An alert that says the same as the last one, counts aside, is held back for an hour (`ALERT_REPEAT_MINUTES`) and then sent once with the total; anything new goes out at once | A flood of log lines, or a fault that repeats every few minutes, becoming a flood of notifications |

### URL

`SECUREPI_ALERT_URL` must start with `https://`. It is written to `/etc/securepi/alert.conf`, readable only by root and the service. With ntfy.sh, anyone who knows the topic name can read the alerts, so the name has to be as hard to guess as a password. A layer can leave `SECUREPI_ALERT_URL` empty and give `ALERT_URL` to the service another way, for example from a secret that is decrypted at boot, through a drop-in with `EnvironmentFile=`. `SECUREPI_HEARTBEAT_URL` follows the same rules and goes into the same file as `HEARTBEAT_URL`. Anyone who knows it can send heartbeats in the device's name.

**Current gaps:**

- Root on the device can stop the alert service or delete the journal before the next run. Alerts make an attack visible while it starts (failed logins, denials), not after an attacker has root.
- Without `SECUREPI_HEARTBEAT_URL` a device that is switched off, crashed or cut off from the network sends nothing, and the absence of alerts looks the same as a quiet day.
- The heartbeat carries no proof of where it comes from. Root on the device can read the URL, stop the alert check and send the heartbeats itself. The signed health reports (section 18) can only come from the device itself, but root on it can still have false values signed.
- The alert text passes through the alert server (ntfy.sh in the example). It holds counts, unit names, user names and IP addresses, no secrets.
- A service that is missing a policy rule causes the same denial on every run. It is reported once an hour until the rule is fixed.

## 17. Incident response

When the device may be compromised, the first reflex, a reboot, is the wrong one: running programs, open connections, `/tmp`, `/run` and the audit log live in RAM and are gone afterwards. `securepi-ir` is part of every image, for root only, and covers the first two steps on the running device: contain, then collect.

| Command | What it does |
|---|---|
| `securepi-ir isolate <ipv4-address>` | Drops all network traffic except SSH from that address |
| `securepi-ir isolate none` | Drops all network traffic, only the serial console is left |
| `securepi-ir release` | Ends the isolation. A reboot does too |
| `securepi-ir collect <nonce-hex>` | Saves the state of the device in one archive in RAM, signed by the TPM |

### Isolation

The rules are an nftables table of their own (`inet securepi_isolation`) that runs before the normal firewall. A packet has to pass both, so isolation can only take access away, and ending it only deletes that table. Connections that are already open are cut as well. DHCP stays allowed, otherwise the device would lose its address, and SSH with it, when the lease ends. Blocked outgoing packets are logged as `nft-isolated:`, which shows what still tries to get out.

The address must have an SSH session open at that moment. A mistyped one is refused, because getting back in without the serial console would take a reboot. Alerts, updates and the heartbeat are cut off too, so the watcher reports the device as down. While isolated, `/run/securepi-ir/isolated` exists, and a unit that must pause meanwhile, for example a network watchdog, can check it with `ConditionPathExists=!`.

### Evidence

`collect` saves processes (with the SHA-256 of the program, also when its file was deleted), connections, the firewall ruleset, kernel messages, modules, mounts, units, the update status, file lists of the RAM disks and the data partition, the journal files and the audit log. Steps that fail are listed in `errors.txt`. Environment variables and the content of files outside the logs are left out because they hold secrets. The logs can still be confidential, so keep the archive private.

`SHA256SUMS` lists every file. The TPM attestation key signs the PCR 8 value together with a hash over the nonce and that list, so a later change to the evidence shows, and the archive is tied to this device, to what it booted and to the nonce.

### Runbook

1. Do not reboot and do not switch the device off. Log in over SSH from a machine you trust, or use the serial console.
2. Isolate the device: `sudo securepi-ir isolate <address of that machine>`.
3. Create a nonce on that machine (`openssl rand -hex 16`), write it down and run `sudo securepi-ir collect <nonce>` on the device.
4. Copy the archive off the device and compare its SHA-256 with the one printed:

   ```bash
   # on the device: a copy in RAM that the SSH user may read
   sudo sh -c 'install -o securepi -m 0400 /run/securepi-ir/evidence-*.tar.gz /tmp/'
   # on the trusted machine
   ssh securepi@<device> 'cat /tmp/evidence-*.tar.gz' > evidence.tar.gz
   ```

5. Check the archive with `tpm2-tools`. `ak.pem` is the attestation key stored when the device was enrolled, not one read from the device now:

   ```bash
   tar -xzf evidence.tar.gz && cd evidence-*/
   sha256sum --quiet -c SHA256SUMS
   cat nonce.txt    # must be your nonce
   tpm2_checkquote -u ../ak.pem -m quote/quote.msg -s quote/quote.sig -f quote/quote.pcrs \
       -g sha256 -q "$(cat nonce.txt SHA256SUMS | sha256sum | cut -d' ' -f1)"
   ```

6. Investigate on the copy: programs outside `/usr`, connections to unknown addresses, new files, logins and SELinux denials around the time of the first sign.
7. Recover: install a signed image that fixes the way in, re-create the data partition if its content cannot be trusted, and replace every secret the device could read (Wi-Fi, SSH and service credentials, alert and heartbeat URLs). Isolation has to end for an update over the network, so close the way in first or re-flash.
8. Write down what happened, how it was noticed and what would have stopped it earlier.

**Current gaps:**

- Root can delete the isolation table, and raw packet sockets do not pass through it. Against an intruder who is root, also cut the device off from outside, for example by blocking it in the router or the access point.
- The quote proves that the archive was not changed after it was signed, not that its content is true. Root, or a changed kernel, can hide things from the tools that collect it.
- SSH during isolation is IPv4 only.
- Renewing the DHCP lease during isolation is allowed by the rules but was not tested on hardware. An isolation that outlasts the lease could lose SSH if it fails, the serial console keeps working.
- Reloading the firewall service flushes all tables and ends the isolation as well.

## 18. Signed health reports (optional)

The heartbeat in section 16 only shows that someone who knows a URL is still calling it. With `SECUREPI_TELEMETRY = "1"` the device sends a health report every 10 minutes that a receiver can verify: which device sent it, what that device booted, and that the report is new and unchanged.

### How a report works

1. `securepi-telemetry` asks the receiver for a nonce (`GET /nonce`): a random number, valid once, for 60 seconds, for this device.
2. It collects the values: version, boot ID, uptime, SELinux mode, firewall unit, failed units, fill level of the data partition, free memory and temperature. A value that cannot be read is sent as `unknown`, never as a good one.
3. The TPM attestation key (section 4) signs PCR 8 and a SHA-256 over the nonce and the report.
4. It sends the report and the quote (`POST /report`).

Both requests use TLS 1.3 with client certificates. The client key is the TPM key of section 15, so the device is enrolled once for both features.

### Receiver

`tools/telemetry-server.py` is a reference receiver in one file (Python 3.10 and `tpm2-tools`). The common name of the client certificate selects the device:

```
devices/<common name>/ak.pem      attestation key, stored at enrollment
devices/<common name>/pcr8.txt    accepted PCR 8 values, one per line
```

```bash
ALERT_URL="https://ntfy.sh/<topic>" tools/telemetry-server.py \
    --cert server.crt --key server.key --ca device-ca.crt --devices devices
```

It accepts a report only if `tpm2_checkquote` confirms the signature, the nonce and the report, the quote covers PCR 8 and no other PCR, and the value is in the device's list. It raises an alert when a report is rejected, a value is bad (SELinux not enforcing, firewall not active, failed units, data partition missing or fuller than 85%), or no valid report came for `--max-age` seconds (1800). Alerts are printed when the state changes, and posted to `ALERT_URL` if it is set.

PCR 8 changes with every release. The value can be computed before the update is rolled out, from the SHA-256 of the new `boot.img` and the SHA-256 of two firmware properties of the device, `signed` and `version` in `/proc/device-tree/chosen/bootloader`, which only change with an EEPROM update:

```bash
python3 - <sha256 of boot.img> <sha256 of signed> <sha256 of version> <<'EOF'
import hashlib, sys
pcr = bytes(32)
for digest in sys.argv[1:]:
    pcr = hashlib.sha256(pcr + bytes.fromhex(digest)).digest()
print(pcr.hex())
EOF
```

Add the new value before the update and remove the old one afterwards. A device that falls back to a removed release is then reported.

### Confinement

| Control | What it prevents |
|---|---|
| Own system user, no capabilities, systemd sandbox, `/dev/tpmrm0` as the only device besides the standard ones | A flaw in the service becoming root |
| Own SELinux domain `securepi_telemetry_t`: the TPM, the key file, the health values, unit status. It cannot start or stop units or look into the services' directories on the data partition | A compromised service reading other services' data |
| Firewall set `telemetry_senders`: TCP 8443 only, name lookups through the resolver stub | Using the service to reach anything else |

**Current gaps:**

- The signature proves which device sent the report and what it booted, not that the values are true. Root on the running device can have the TPM sign any text. PCR 8 covers `boot.img` and, through the dm-verity root hash inside it, the root filesystem, not what happens in memory later.
- `firewall=active` means that the ruleset was loaded at boot. Root can change the rules afterwards without changing this value.
- Access to the TPM device is all or nothing: a compromised report service could also ask the TPM for other operations, for example to unseal the data partition's key, which is bound to PCR 8 only.
- The receiver keeps its state in memory. After a restart a silent device is reported once `--max-age` has passed again.

## Attacks tested on hardware

Each control was checked the same way: run the attack against a build without the defense, then confirm the defense stops it on the Pi.

### Kernel and system hardening

| Attack | Without the defense | With the defense | Control |
|---|---|---|---|
| Read kernel pointers from `/proc/kallsyms` | Real addresses | All zeros | `kptr_restrict=2` |
| Read boot-time addresses with `dmesg` | Full kernel log | Denied for non-root | `dmesg_restrict=1` |
| `cat /proc/1/maps` as another user | Address layout of PID 1 | Permission denied | Kernel ptrace access check |
| Read `/proc/<pid>/mem` of an unrelated process of the same user | Its memory | Permission denied, only its own child processes stay readable | Yama, `ptrace_scope=1` |
| Start a program copied to `/tmp`, `/var/tmp`, `/dev/shm`, `/run/lock` or `/run/user/<uid>` | It runs | Permission denied | `noexec` |
| `su root` as `securepi` | Root shell | Fails, root account locked | No root login |
| Child process trying to gain privileges | Works | Blocked, `NoNewPrivs` is `1` | `NoNewPrivileges` |
| `setenforce 0` as root | SELinux permissive | `Invalid argument`, stays enforcing | `SECURITY_SELINUX_DEVELOP=n` |
| Load a SELinux policy as root, with `load_policy` or directly through `/sys/fs/selinux/load` | Loaded | `Permission denied`, and the lock cannot be turned off | `secure_mode_policyload` |
| Load a kernel module without its signature, or with one byte changed, as root | Loaded with a warning | `Key was rejected by service`, the original still loads | `MODULE_SIG_FORCE` |
| Open `/dev/mem` or switch lockdown off as root | `/dev/mem` opens | `Operation not permitted` for both | Lockdown LSM |
| A service allocates 700 MB | No limit | Killed at 512 MB, nothing else affected. 300 MB still works | `MemoryMax=` |
| Read `/proc/config.gz` as a normal user | The full kernel configuration | File gone | `IKCONFIG=n` |
| Read kernel memory through `/proc/kcore` | File present | File gone | `PROC_KCORE=n` |
| `mount -o remount,rw /` and write a backdoor | Worked | Closed by dm-verity (below) | dm-verity |

### Secure boot chain

| Attack | Result on hardware | Control |
|---|---|---|
| Boot a FIT kernel signed with the wrong key | U-Boot refuses it, no kernel boots | FIT signature check |
| Flash an EEPROM or `boot.img` signed with the wrong key on a locked board | Rejected by the EEPROM | OTP-anchored secure boot |

### Unsigned files on the boot partition

| Attack | Result on hardware | Control |
|---|---|---|
| Add a line to `boot.scr` on the boot partition | Before: U-Boot ran the edited script, PCR 8 stayed the same and the data partition unlocked. After: U-Boot reads no script | Boot command built into U-Boot |
| Put a `uboot.env` with a new `bootcmd` on the boot partition | Ignored, `Loading Environment from nowhere` | `CONFIG_ENV_IS_NOWHERE` |

### dm-verity (SD card taken out and modified on another machine)

| Attack | Result on hardware |
|---|---|
| Mount the root partition read-write and append to a file | Superblock mismatch, `data block 0 is corrupted`, kernel panic at about 2.9 s |
| Patch bytes in place without changing any length (block 73442, located with `debugfs`) | Boots, but reading that block fails with an I/O error at about 7.4 s; the changed code never runs |

The partition was restored afterwards by writing `rootfs.ext4.verity` back with `dd`.

### TPM SPI bus sniffing

| Step | Result on hardware |
|---|---|
| Trace the TPM traffic during unseal (`TSS2_LOG`) | The 64-byte LUKS key visible in clear in the `TPM2_Unseal` response |
| Repeat with salted, encrypted sessions | Only ciphertext on the bus; the unsealed key still matches |
| Fresh image, provision, cold reboot | PCR 8 matched the computed value and the data partition unlocked through the encrypted session |

### Remote attestation

| Attack | Result on hardware | Control |
|---|---|---|
| Sign a health message with the device identity key, then replay the recording later | `Verified OK` both times, a signature alone says nothing about when it was made or what booted | None, the reason for quotes |
| Replay a valid quote against the verifier's next nonce | `Error validating nonce from quote` | Nonce in the quote |
| Change the PCR 8 value in a valid quote | `PCR values failed to match quote's digest` | TPM signature over the PCR digest |
| Check a valid quote against a key that is not the enrolled one | `Verify signature failed` | Enrolled attestation key |
| Enroll a key from a laptop as a device AK and sign a quote with the verifier's nonce and the expected PCR 8 | Accepted when the verifier trusts any AK it is given | Enrollment below |
| Present a self-made certificate for the EK | `verification failed`, not issued by the Infineon CA | EK certificate chain |
| Ask the real device to activate a credential made for another AK | `integrity check failed` | Credential activation |
| Send another key, signed by that key, with a device's binding quote | The quote's qualifying data does not match | Identity key hash in the quote |
| Send the device's identity public key without its private key | Identity signature does not verify | Identity key signature over the binding |
| Re-flash the SD card and read the attestation key again | Same public key, the keys live in the TPM | Keys persisted in the TPM |
| Quote from a device running an image the verifier does not expect | Signature and nonce valid, PCR 8 differs from the expected value | PCR 8 comparison |
| Reboot and read the attestation key again | Same public key, the provisioning service creates nothing new | Keys persisted in the TPM |

### OP-TEE

| Attack (as root on Linux) | Result on hardware | Control |
|---|---|---|
| Store a known string with the secure storage TA, then search the secure storage folder for it | No match in any file, object names hidden too | OP-TEE secure storage encryption |
| Read OP-TEE RAM (0x1D000000) through `/dev/mem` | `Bad address`, the range is not mapped by Linux | `nomap` reserved memory, `STRICT_DEVMEM` |
| Use `tee-supplicant`'s permissions to read `/etc/shadow`, the LUKS data, the TPM or the raw SD card | Allowed as `initrc_t`, denied as `tee_supplicant_t` | SELinux domain for `tee-supplicant` |
| Copy the device identity key to another machine | No key file anywhere, secure storage holds only encrypted blobs; root can only ask for signatures on this device | Key generated and kept inside the `securepi-keystore` TA |
| Flash the image twice and compare the identity key from the first boot | Same key both times before the fix, a different key after it | OP-TEE PRNG seeded from the hardware RNG |

### Updates

| Attack | Result on hardware | Control |
|---|---|---|
| Flip one bit 100 MiB into a signed bundle | `rauc info` still shows a valid signature (it covers the manifest), the install fails at `data block 25600 is corrupted`, exactly the changed block, and slot B is never armed | dm-verity over the bundle |
| Re-sign a real bundle with a self-made CA that copies our certificate names | `unable to get local issuer certificate`, nothing written | Keyring on the dm-verity root |
| Install an older release that is genuinely signed | Before: accepted, and the update even got its own sealed data key. After: `bundle version 1.0 is older than the running 1.1, refusing the downgrade` | Pre-install version check |
| Install a signed bundle with a newer version string but an older security version (1.6 with security version 0 on a device whose floor is 1) | `bundle security version 0 is below the rollback floor 1, refusing it` | Rollback floor in the TPM |
| Ask the update service to install a bundle as a normal user, over D-Bus | Before: the request was accepted, only the bundle checks were left. After: `Access denied` | D-Bus policy, root only |
| Overwrite the rollback floor index in the TPM with zeros | `inconsistent attributes`, bits can only be set | TPM NV bit field |
| A trial boot that never completes | Rebooted by the deadline 302 s after power on | Trial boot timeout |
| Cut the power while the new root filesystem is written (48 %) | Boots the committed slot, same PCR 8, data unlocked, `autoboot.txt` unchanged | A/B slots, commit only after a good boot |
| Install a release whose data key cannot be unsealed | New slot boots, `tpm-luks-unlock` and the health check fail, the slot stays bad. Before: it stayed on the broken slot until someone rebooted. After: it rebooted by itself 9.8 s after power on and came back on the old slot | Health check before commit, reboot out of a failed trial boot |
| Edit `autoboot.txt` on the SD card to boot the previous release after an update | The old release boots, the TPM has no key for it (`the handle is not correct for the use`), the data partition stays locked | Per-slot key, deleted at commit |
| Update 1.0 to 1.1 to 1.2, from a file and streamed over HTTP | Each time the predicted PCR 8 matched the real one on the new slot, the slot unlocked the data partition and was committed | Per-slot sealing with PCR 8 prediction |

### Network firewall

| Attack | Result on hardware | Control |
|---|---|---|
| Open a backdoor on port 4444 and connect to it from another machine on the LAN | Before: a root shell, `/etc/shadow` readable. After: the connection times out, logged as `nft-drop-in DPT=4444` | `input` policy drop |
| From a process on the device, connect out to an arbitrary host (phone home) | Before: the host received the device's hostname, `id` and serial. After: dropped, logged as `nft-drop-out`, nothing received | `output` policy drop, egress tied to services |
| `wget` to the internet from a process that is not an allowed service | Dropped, logged as `nft-drop-out DPT=80` | Egress tied to services |
| Send a DNS query straight to a rogue nameserver | Dropped, logged as `nft-drop-out DPT=53` | Only `systemd-resolved` may send DNS |
| From a process that is not an allowed service, encode data in DNS query names sent to the stub (DNS tunnelling) | Before: the resolver forwarded the query and the data left. After: dropped at the stub, logged as `nft-drop-out OUT=lo DST=127.0.0.53` | Stub lookups limited to `dns_clients` |
| The same through `resolvectl` (D-Bus) as unconfined root | Not blocked, the resolver forwards the query | SELinux denies this to confined service domains, not to unconfined root (see the gaps above) |
| As unconfined root, move the shell into the `systemd-resolved` cgroup and connect out on port 53 | Before: reached any host. After: an internet host is dropped and logged, a host on the local network is still reached | Resolver limited to local nameservers |
| As unconfined root, run `nft flush ruleset`, then repeat the attacks above | The firewall is gone until the next boot and the attacks work again | None, root has `CAP_NET_ADMIN` (see the gaps above) |

### SSH

Attacked first with stock OpenSSH (Yocto defaults, port 22 open), then with `SECUREPI_SSH = "1"`.

| Attack | Result on hardware | Control |
|---|---|---|
| Guess passwords from another machine on the LAN | Before: `securepi` / `123` was accepted, and only the missing SELinux rule for SSH logins kept the attacker from a shell. After: only `publickey` is offered | Keys only |
| Log in as `root` or `admin` with a valid key | `Permission denied (publickey)` | `PermitRootLogin no`, `AllowUsers` |
| Connect with an old cipher (`aes128-cbc`) | `no matching cipher found` | Current algorithms only |
| Forward a port through the device to the resolver stub, open a SOCKS proxy to the router | Before: sshd accepted the tunnels, the firewall dropped the traffic (sshd has no egress permission). After: `administratively prohibited`, logged | `DisableForwarding`, egress firewall |
| Reboot and compare the host key fingerprint | Before: a new key on every boot, `REMOTE HOST IDENTIFICATION HAS CHANGED` on the client. After: the same key across reboots and updates | Host key on the data partition |
| Open 8 connections in a row from one address | 4 accepted, the rest dropped and logged as `nft-drop-in DPT=22` | Per-address rate limit |
| Look for failed logins in the logs | Before: nothing, sshd could not write to `/dev/log`. After: `Invalid user admin from <address>` | SELinux logging rule |

### Logging

| Attack | Result on hardware | Control |
|---|---|---|
| Log an SSH login attempt as `hacker` and a message with `logger`, then reboot | Before: both gone after the reboot, and before that only in a separate syslog file the journal did not see. After: both in the journal of the previous boot (`journalctl -b -1`) | Persistent journal, one log |
| Change one character of a sealed entry in a copy of the journal file | `File corruption detected`, `FAIL`, while the untouched copy passes | Forward Secure Sealing |

### Remote logging

Attacked first with plain syslog over UDP, then with the upload over mutual TLS.

| Attack | Result on hardware | Control |
|---|---|---|
| Capture the traffic between device and log server | Before: `token=MY-SECRET-123` readable in `tcpdump`. After: only TLS records, the secret not in the capture, while the entries arrive on the server | TLS 1.3 |
| Upload a forged entry in the device's name without a client certificate | Before: stored like a real line. After: `400 No required SSL certificate was sent`, nothing stored | Client certificate required |
| Upload with a self-made certificate carrying the device's name | `400 The SSL certificate error` (`self-signed certificate`), nothing stored | Certificate must chain to the device CA |
| Upload without a certificate to `systemd-journal-remote` directly, configured with `TrustedCertificateFile=` | Accepted (`HTTP 202`, "Certificate checking disabled") | None: why the TLS terminator is required |
| As root on the device, delete the journal file that holds an intruder's trace | Gone on the device, kept on the server, together with the `sudo` command that deleted it | Upload as entries are written |
| Use the TLS key file with OpenSSL but without the TPM | `Could not find private key`: the file holds only a blob the TPM has to load | Key created inside the TPM |

### Security alerts

| Attack | Result on hardware | Control |
|---|---|---|
| 3 SSH logins as `attacker` from another machine, a service that crashes, an SELinux denial | Before: only in the journal and audit log, nobody notified. After: one push within 5 minutes listing all three, with the attacker's address | `securepi-alert` |
| Send HTTPS to servers with a self-signed, an expired and a wrong-host certificate | BusyBox `wget`: accepted all three. `curl`: refused all three (`SSL certificate problem`) | `curl` with the system CA certificates |
| Reboot right after a service failed, before the next run | The failure arrives in the first alert after the reboot | Bookmark on the data partition |
| As root, stop the alert timer, then 3 SSH logins as `attacker` | Before: no notification at all. After: the watcher reported the device as down once the period and grace time had passed without a heartbeat, and up again within a minute of the timer being started | Heartbeat sent by the alert check |

### Incident response

| Attack | Result on hardware | Control |
|---|---|---|
| Keep a download running from a service that is allowed out, then isolate the device | Before: the file keeps growing. After: not one more byte, and new connections from the same service time out and are logged as `nft-isolated:` | Isolation table before the normal firewall |
| Connect to SSH over another address (IPv6) while the device is isolated for one IPv4 address | Before: port 22 open. During isolation: no answer, while new logins from the allowed address work. After `release`: open again | Isolation table |
| Isolate with an address that has no SSH session | Refused, nothing changed | Check for an open session |
| `isolate none` | SSH unreachable from everywhere until the isolation ended | Isolation table |
| Change a collected log and its line in `SHA256SUMS` | `tpm2_checkquote` rejects the archive | TPM quote over the list |
| Present an archive with another nonce | `tpm2_checkquote` rejects it | Nonce in the quote |

### Signed health reports

| Attack | Result on hardware | Control |
|---|---|---|
| Call the heartbeat URL of section 16 from another computer | Accepted, the watcher cannot tell it from the device | None, the reason for signed reports |
| Connect to the receiver without a client certificate, or with one from another CA that carries the device's name | TLS handshake refused | Mutual TLS |
| Send the same report twice, or an old report after asking for a new nonce | Rejected | Nonce valid once, part of the signed data |
| Change `failed_units=3` to `failed_units=0` in a signed report | `tpm2_checkquote` rejects it | Hash of the report in the quote |
| Have the TPM quote another PCR, alone or together with PCR 8 | Rejected | The receiver accepts PCR 8 alone |
| Boot a release whose PCR 8 the receiver does not know | Rejected and reported as an unexpected boot state. Accepted once the value, computed from `boot.img`, was added | PCR 8 list |
| Let a service fail | The next report names it, the receiver raises an alert and reports the recovery | Health values |
| Stop the reports | Alert after `--max-age` seconds | Receiver |
| Answer the device with a self-signed server certificate | The device sends nothing (`no nonce from the receiver`) | Receiver's certificate must chain to the configured CA |
| Connect from the report service's cgroup to another server on port 443 | Dropped, logged as `nft-drop-out` | Firewall set |
| Hold a connection to the receiver open without a handshake | Other devices are served without delay | Handshake in its own thread with a time limit |

### Login and root access

| Attack | Result on hardware | Control |
|---|---|---|
| Log in on the serial console with the former default password `123` | Before: a shell, and root with `sudo -i`. After: `Login incorrect` | Own password hash |
| Run `sudo` in a session opened with the SSH key, without the password | Before: root. After: `a password is required` | `sudo` asks for the password |

### Penetration test of the whole device

After the single controls above, the whole device was attacked the way an attacker would go about it: reconnaissance, the reachable service, the local network, a compromised service, then the binaries themselves.

| Starting point | What the attacker reaches | Stopped by |
|---|---|---|
| Internet | Nothing, every port on the public IPv6 address is filtered | Device firewall, in addition to the router |
| Local network | SSH only, keys only and rate limited | Firewall, sshd configuration |
| Compromised service | Its own secrets and its own network permissions | File permissions, its SELinux domain, per-service egress |
| Serial console | A login prompt | Own password, no default |
| Stolen SSH key | A shell as `securepi`, no root | `sudo` asks for the password |
| Removed SD card | The root filesystem, including the login password hash. The data partition stays encrypted, and changes to the system are detected | LUKS with a TPM-sealed key, dm-verity, secure boot, a long passphrase |

| Test | Result on hardware | Fixed by |
|---|---|---|
| TCP scan of all ports, IPv4 and IPv6 | Only port 22 open, everything else filtered. On the device, nothing listens that is not planned | - |
| UDP scan of the 100 most common ports | All `open\|filtered`, no answers | - |
| Fingerprint SSH | OpenSSH 9.6 with current algorithms and strict key exchange (Terrapin). The version falls in the regreSSHion range (CVE-2024-6387), but the Yocto recipe carries the fix: a false positive for scanners that only read the version | - |
| Send one forged IPv6 router advertisement with a DNS server (RDNSS) from another machine on the LAN | Before: the device added the attacker as a DNS server at once. After: ignored | `UseDNS=no` for router advertisements and DHCPv6 |
| Read the device's IPv6 addresses | Before: derived from the MAC address (EUI-64), which identifies the board on every network. After: random | `stable-privacy`, `prefixstable` |
| List SUID and SGID files | Before: 8, five of them not needed and the D-Bus helper executable by anyone. After: 3, and the build fails on any new one | SUID allowlist |
| List the SELinux domain of every process | Every service in its own domain, only the login session unconfined | - |
| As a service user, read other secrets, write system paths, run `sudo` or `nft` | Denied, only its own secrets are readable | File permissions |
| Run `checksec` on all 355 programs | NX on all of them, PIE and full RELRO on all but one prebuilt Raspberry Pi 4 tool (`vl805`). Missing stack canaries only in programs without stack buffers | `vl805` and an unused desktop tool removed |

## Roadmap

| Area | Status |
|---|---|
| Minimal distro and toolchain hardening | Done |
| Kernel and system hardening | Done |
| SELinux enforcing with a custom policy | Done |
| LUKS2 data partition with a TPM-sealed key and measured boot | Done |
| Secure boot chain (OTP, EEPROM, boot.img, FIT) | Done |
| dm-verity root filesystem | Done |
| Encrypted TPM sessions | Done |
| OP-TEE secure world | Done |
| Custom OP-TEE trusted applications | Done |
| Device identity, remote attestation, pinned TPM key | Done |
| RAUC A/B updates with signed bundles | Done |
| nftables deny-by-default firewall | Done |
| Optional key-only SSH | Done |
| Penetration test of the whole device | Done |
| Persistent, sealed journal | Done |
| Remote logging over mutual TLS with a TPM-held key | Done |
| Security alerts from the journal, with a heartbeat | Done |
| Incident response: network isolation and signed evidence | Done |
| Signed health reports over mutual TLS | Done |

## Hardware and host

| | |
|---|---|
| Target | Raspberry Pi 5, microSD card, SPI TPM 2.0 module on the GPIO header (tested with an Infineon SLB9672 board from LetsTrust) |
| Console | 3.3 V UART at 115200 baud, for example the Raspberry Pi Debug Probe. The image has no Wi-Fi and, unless enabled, no SSH. |
| Build host | Linux (native or VM), ARM64 or x86-64, 100 GB or more free disk (see Getting started) |
| Yocto | Scarthgap (5.0 LTS), `linux-raspberrypi` 6.12, systemd |

## Getting started

### Requirements

- Raspberry Pi 5, microSD card, SPI TPM 2.0 module on the GPIO header, 3.3 V serial console
- Linux build host (native or VM), Ubuntu 22.04 or 24.04, ARM64 or x86-64
- 4 or more CPU cores, 8 GB RAM (16 GB recommended), 100 GB or more free disk

Host packages and kas:

```bash
sudo apt-get update
sudo apt-get install -y git python3 python3-pip gcc make chrpath diffstat \
  liblz4-tool zstd gawk wget file cpio xz-utils build-essential libssl-dev \
  libelf-dev texinfo iputils-ping curl
pip3 install kas
```

### Signing keys

The image is signed at build time, so create your own keys before the first build. The repository only contains example public certificates.

```bash
git clone https://github.com/ahmedmoabdeldayem/securepi.git
cd securepi
mkdir -p keys/fit-signing keys/bootloader-signing keys/ta-signing keys/rauc-signing

# FIT image (kernel + device tree), checked by U-Boot
openssl genrsa -out keys/fit-signing/securepi-fit-key.key 2048
openssl req -batch -new -x509 -days 3650 -subj "/CN=SecurePi FIT signing" \
  -key keys/fit-signing/securepi-fit-key.key -out keys/fit-signing/securepi-fit-key.crt

# EEPROM firmware and boot.img, checked by the boot ROM and the EEPROM
openssl genrsa -out keys/bootloader-signing/securepi-bootloader-key.key 2048
openssl req -batch -new -x509 -days 3650 -subj "/CN=SecurePi bootloader signing" \
  -key keys/bootloader-signing/securepi-bootloader-key.key \
  -out keys/bootloader-signing/securepi-bootloader-key.crt

# OP-TEE trusted applications, checked by OP-TEE before it loads them
openssl genrsa -out keys/ta-signing/securepi-ta-key.key 3072

# RAUC update bundles: a CA the device trusts, and a code signing key it issues
cd keys/rauc-signing
openssl req -batch -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 3650 \
  -subj "/O=SecurePi/CN=SecurePi RAUC CA" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -keyout securepi-rauc-ca.key -out securepi-rauc-ca.crt
openssl req -batch -new -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes \
  -subj "/O=SecurePi/CN=SecurePi RAUC bundle signing" \
  -keyout securepi-rauc-key.key -out securepi-rauc-key.csr
printf '%s\n' "basicConstraints=critical,CA:FALSE" "keyUsage=critical,digitalSignature" \
  "extendedKeyUsage=codeSigning" > signing.ext
openssl x509 -req -days 1825 -in securepi-rauc-key.csr -CA securepi-rauc-ca.crt \
  -CAkey securepi-rauc-ca.key -CAcreateserial -extfile signing.ext -out securepi-rauc-key.crt
rm securepi-rauc-key.csr signing.ext securepi-rauc-ca.srl
cd ../..
```

The build needs `securepi-rauc-key.key`, `securepi-rauc-key.crt` and `securepi-rauc-ca.crt`, but not the CA private key. Move `securepi-rauc-ca.key` off the build host once the signing certificate is issued.

Keep a backup of the private keys. Once the bootloader key hash is written to the OTP fuses, that key cannot be replaced, and a signing key mistake permanently bricks a locked board. Read [SECURITY.md](SECURITY.md) before enabling OTP locking.

### Build

Choose the login password of the `securepi` user first. Only its hash is stored, in a file outside the repository. The build does not start without it:

```bash
openssl passwd -6 -salt "rounds=500000\$$(openssl rand -hex 8)" > ~/securepi-login-hash
```

```yaml
# login.yml
header:
  version: 14
local_conf_header:
  login: |
    SECUREPI_LOGIN_HASH_FILE = "/home/user/securepi-login-hash"
```

```bash
kas build kas.yml:login.yml
```

kas clones the upstream layers listed in `kas.yml` and builds the SD card image (`securepi-image`) and the signed update bundle (`securepi-bundle`). The first build takes a few hours, later builds a few minutes. To update a device that is already running, install the bundle instead of flashing (section 11).

### Optional SSH

SSH is off by default. To build an image with SSH for the `securepi` user, put the allowed public keys in a file (one per line) and add an overlay for kas:

```yaml
# ssh.yml
header:
  version: 14
local_conf_header:
  ssh: |
    SECUREPI_SSH = "1"
    SECUREPI_SSH_AUTHORIZED_KEYS = "/home/user/securepi-authorized-keys"
```

```bash
kas build kas.yml:login.yml:ssh.yml
```

The host key is created once the data partition is unlocked, so on a freshly flashed device SSH answers after `tpm-luks-provision` (see First boot). Then connect from the local network with `ssh securepi@<device address>`.

### Optional remote logging

Off by default. It needs a log server with a TLS terminator that requires client certificates (section 15), a device CA, and the TPM attestation key from section 4. Add to the kas overlay:

```yaml
local_conf_header:
  log-upload: |
    SECUREPI_LOG_UPLOAD = "1"
    SECUREPI_LOG_UPLOAD_URL = "https://logs.example.org:19532"
    SECUREPI_LOG_UPLOAD_CA = "/home/user/device-ca.crt"
```

Then enroll each device once (section 15): run `securepi-tls-identity request <nonce> <dir>` as root, check the certification against the pinned attestation key, sign the request with the device CA and store the certificate with `securepi-tls-identity install-cert`.

### Optional security alerts

Off by default. Add to the kas overlay, with an HTTPS URL that takes a plain text POST (here an ntfy.sh topic, subscribe to it in the ntfy app):

```yaml
local_conf_header:
  alerts: |
    SECUREPI_ALERT = "1"
    SECUREPI_ALERT_URL = "https://ntfy.sh/<hard to guess topic name>"
    SECUREPI_HEARTBEAT_URL = "https://hc-ping.com/<check uuid>"
```

The heartbeat URL is optional (section 16, Heartbeat).

### Optional signed health reports

Off by default. They need a receiver (section 18) and a device CA. The port is always 8443. Add to the kas overlay:

```yaml
local_conf_header:
  telemetry: |
    SECUREPI_TELEMETRY = "1"
    SECUREPI_TELEMETRY_URL = "https://telemetry.example.org:8443"
    SECUREPI_TELEMETRY_CA = "/home/user/device-ca.crt"
```

Then enroll each device once as for remote logging (section 15) and store its attestation key and PCR 8 value on the receiver.

### Flash

```bash
lsblk    # find the SD card, never use the build host's own disk
bzcat build/tmp/deploy/images/raspberrypi5/securepi-image-raspberrypi5.rootfs.wic.bz2 \
  | sudo dd of=/dev/sdX bs=4M conv=fsync status=progress && sync
```

### First boot

The image has no Wi-Fi and, unless enabled, no SSH, so connect to the serial console (115200 baud), for example with a Raspberry Pi Debug Probe. Log in as `securepi` with your password and run once:

```bash
sudo tpm-luks-provision    # seals the LUKS key to this boot; wipes the data partition
```

Run it again after every full re-flash. The first boot that then unlocks the data partition prints the journal verification key on the console: store it off the device (section 14).

## Repository layout

```
kas.yml                       Upstream layers and branches used by the build
yocto/layers/meta-securepi/   The SecurePi layer and distro
  conf/distro/securepi.conf     Distro policy: secure boot, dm-verity, SELinux, TPM, hardening flags
  recipes-bsp/                  TF-A armstub, U-Boot, FIT signing, signed boot.img and EEPROM, TPM overlay
  recipes-connectivity/         Optional SSH (hardened sshd, authorized keys, firewall rule), TPM-held TLS identity, log upload, signed health reports
  recipes-kernel/linux/         Kernel hardening fragment
  recipes-core/                 Image, RAUC config, update bundle, slot switching, health check and update check, persistent journal, sysctl, busybox, banner
  recipes-security/             OP-TEE, SELinux policy, measured boot, TPM-sealed LUKS, attestation, nftables firewall, security alerts, incident response
tools/telemetry-server.py     Reference receiver for the signed health reports
keys/                         Example public certificates; private keys are git-ignored
```

The upstream layers (poky, meta-raspberrypi and others) are not part of this repository; `kas.yml` lists the repositories and branches.

## Contributing and license

Issues and pull requests are welcome. Development happens on the `dev` branch. `main` only gets changes that were tested on hardware, so please open pull requests against `dev`. Don't commit secrets or private keys, follow Scarthgap conventions, put kernel options in the config fragment and SELinux rules in `recipes-security/selinux-policy/`, and say what the change protects against and how you tested it.

Security problems: see [SECURITY.md](SECURITY.md).

The project's own files (the meta-securepi layer and the documentation) are licensed under the [MIT License](LICENSE). Images built with this project also contain third-party software (the Linux kernel, U-Boot, BusyBox, systemd, cryptsetup, the tpm2 stack and other Yocto components) under their own licenses, mostly GPL-2.0, GPL-3.0, LGPL and permissive licenses. The license manifest under `build/tmp/deploy/licenses/` lists them for each build.
