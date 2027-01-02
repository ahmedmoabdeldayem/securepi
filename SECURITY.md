# Security Policy

SecurePi is a reference implementation of a hardened Linux stack for the
Raspberry Pi 5 (secure boot, dm-verity, LUKS with a TPM-sealed key, SELinux,
kernel hardening, OP-TEE, remote attestation, signed A/B updates, a
deny-by-default firewall, optional key-only SSH, a persistent sealed journal,
optional remote logging over mutual TLS, optional security alerts, incident
response tooling, optional signed health reports). It is not a finished product.
Read the notes below before you build anything you rely on.

## Reporting a vulnerability

For a problem in this project's own code (the `meta-securepi` layer and the
docs), open a GitHub issue, or use private vulnerability reporting ("Report a
vulnerability" on the Security tab) for anything sensitive. Please don't post
working exploits in public issues.

Problems in upstream components (Linux, U-Boot, BusyBox, systemd, cryptsetup,
the tpm2 stack and so on) should go to those projects. Use `cve-check` and an
SBOM to track them for your own builds.

## Before real use

**Set a strong login password.** There is no default password. The build needs
the hash of your own one (`SECUREPI_LOGIN_HASH_FILE`, see Getting started in the
[README](README.md)). The hash can be read from a copied SD card, so use a long
passphrase. The root filesystem is read-only, so changing the password takes a
new release.

**Create your own signing keys.** The `.crt` files in `keys/` are example public
certificates. Create your own keys for FIT, EEPROM and `boot.img`, trusted
application and update bundle signing (see Getting started in the
[README](README.md)). Private keys are git-ignored and are not in this
repository.

**Update devices that run an older release.** Releases with security version 1
had the public default password `123` and passwordless `sudo`. Once a device has
committed a release with security version 2, it refuses to install them.

## OTP is permanent

Enabling secure boot writes a public key hash into the Pi's one-time
programmable fuses. This cannot be undone, and a mistake with the signing key
can permanently brick a locked board. Understand the whole secure boot chain and
practice on a board you can afford to lose before enabling OTP locking.

## Scope

Features marked Done in the README are implemented and were tested on hardware.
Features marked In progress or Planned are not implemented and give no
protection.
The README also lists the known gaps in the current image, for example that
OP-TEE on the Pi 5 has no hardware memory isolation and no hardware unique key.
Debugging the ARM cores over JTAG has to be enabled in `config.txt`, which is part
of the signed `boot.img` and does not enable it. The separate JTAG port of the
VideoCore processor is not locked in OTP. The TPM bus encryption protects against a passive sniffer only, not against
an active device placed between the SoC and the TPM. For updates, `autoboot.txt`
is not signed, and root on the device can reset the rollback floor because the
TPM owner hierarchy has no password. The nftables firewall ties outbound
access and name lookups to services, but unconfined root on the console can
remove it (`nft flush ruleset`) or borrow an allowed service's cgroup, and root
or an allowed service can still tunnel data out through DNS queries. Optional
SSH logs users into the same unconfined domain as the console. DNS servers come
from DHCPv4, which is not authenticated, so a rogue DHCP server on the local
network can still set them. The journal is persistent and sealed, but root can
still delete it, and `journalctl --verify` can report false failures for files
that span a journald restart. The remote log server must check client
certificates itself or behind a TLS terminator: some builds of
systemd-journal-remote cannot, and accept any client. Security alerts stop
when root stops the service or the device goes offline. The optional heartbeat
reports that silence, but it is not signed, so root on the device can send
heartbeats in its place. The incident response tool runs on the device it
examines: root can end the network isolation and can hide things from the
evidence collection, whose TPM signature only shows that the archive was not
changed afterwards. In the same way a signed health report proves the device
and what it booted, not that its values are true: root on the running device
can have the TPM sign any text.
