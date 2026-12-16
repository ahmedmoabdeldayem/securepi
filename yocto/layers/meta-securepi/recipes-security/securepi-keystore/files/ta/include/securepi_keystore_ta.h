/*
 * securepi-keystore: interface shared by the trusted application and its
 * Linux client.
 */
#ifndef SECUREPI_KEYSTORE_TA_H
#define SECUREPI_KEYSTORE_TA_H

#define TA_SECUREPI_KEYSTORE_UUID \
	{ 0xd944d03b, 0x5261, 0x47a4, \
		{ 0xb2, 0x20, 0xb7, 0x26, 0x37, 0x13, 0xf9, 0x92 } }

/*
 * Public key of the device identity key, created on first use.
 * param[0] (memref output) uncompressed P-256 point: 0x04 || X || Y
 */
#define KEYSTORE_CMD_GET_PUBLIC_KEY	0

/*
 * Sign a SHA-256 digest with the device identity key.
 * param[0] (memref input)  32 byte SHA-256 digest
 * param[1] (memref output) raw ECDSA signature: r || s
 */
#define KEYSTORE_CMD_SIGN_DIGEST	1

#define KEYSTORE_DIGEST_SIZE		32
#define KEYSTORE_PUBLIC_KEY_SIZE	65
#define KEYSTORE_SIGNATURE_SIZE		64

#endif /* SECUREPI_KEYSTORE_TA_H */
