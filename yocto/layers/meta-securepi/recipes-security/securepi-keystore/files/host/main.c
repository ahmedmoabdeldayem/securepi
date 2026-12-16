/*
 * securepi-keystore: Linux client of the securepi-keystore trusted application
 *
 *   securepi-keystore pubkey   print the device public key (PEM)
 *   securepi-keystore sign     read a 32 byte SHA-256 digest on stdin,
 *                              write a DER ECDSA signature on stdout
 *
 * Verify with OpenSSL:
 *   securepi-keystore pubkey > device.pub
 *   openssl dgst -sha256 -binary msg | securepi-keystore sign > msg.sig
 *   openssl dgst -sha256 -verify device.pub -signature msg.sig msg
 */
#include <err.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include <tee_client_api.h>

#include <securepi_keystore_ta.h>

/* DER SubjectPublicKeyInfo header for an uncompressed P-256 public key */
static const uint8_t p256_spki_header[] = {
	0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02,
	0x01, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03,
	0x42, 0x00,
};

struct keystore {
	TEEC_Context ctx;
	TEEC_Session sess;
};

static void keystore_open(struct keystore *ks)
{
	const TEEC_UUID uuid = TA_SECUREPI_KEYSTORE_UUID;
	uint32_t origin;
	TEEC_Result res;

	res = TEEC_InitializeContext(NULL, &ks->ctx);
	if (res != TEEC_SUCCESS)
		errx(1, "TEEC_InitializeContext failed: 0x%x", res);

	res = TEEC_OpenSession(&ks->ctx, &ks->sess, &uuid, TEEC_LOGIN_PUBLIC,
			       NULL, NULL, &origin);
	if (res != TEEC_SUCCESS)
		errx(1, "TEEC_OpenSession failed: 0x%x origin 0x%x", res, origin);
}

static void keystore_close(struct keystore *ks)
{
	TEEC_CloseSession(&ks->sess);
	TEEC_FinalizeContext(&ks->ctx);
}

static void invoke(struct keystore *ks, uint32_t cmd, TEEC_Operation *op)
{
	uint32_t origin;
	TEEC_Result res;

	res = TEEC_InvokeCommand(&ks->sess, cmd, op, &origin);
	if (res != TEEC_SUCCESS)
		errx(1, "command %u failed: 0x%x origin 0x%x", cmd, res, origin);
}

static void print_pem(const uint8_t *der, size_t len)
{
	static const char b64[] =
		"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
	size_t i, col = 0;

	printf("-----BEGIN PUBLIC KEY-----\n");
	for (i = 0; i < len; i += 3) {
		uint32_t v = der[i] << 16;
		char out[4];

		if (i + 1 < len)
			v |= der[i + 1] << 8;
		if (i + 2 < len)
			v |= der[i + 2];
		out[0] = b64[(v >> 18) & 0x3f];
		out[1] = b64[(v >> 12) & 0x3f];
		out[2] = i + 1 < len ? b64[(v >> 6) & 0x3f] : '=';
		out[3] = i + 2 < len ? b64[v & 0x3f] : '=';
		fwrite(out, 1, 4, stdout);
		col += 4;
		if (col == 64) {
			putchar('\n');
			col = 0;
		}
	}
	if (col)
		putchar('\n');
	printf("-----END PUBLIC KEY-----\n");
}

static void cmd_pubkey(struct keystore *ks)
{
	uint8_t der[sizeof(p256_spki_header) + KEYSTORE_PUBLIC_KEY_SIZE];
	TEEC_Operation op;

	memset(&op, 0, sizeof(op));
	op.paramTypes = TEEC_PARAM_TYPES(TEEC_MEMREF_TEMP_OUTPUT, TEEC_NONE,
					 TEEC_NONE, TEEC_NONE);
	op.params[0].tmpref.buffer = der + sizeof(p256_spki_header);
	op.params[0].tmpref.size = KEYSTORE_PUBLIC_KEY_SIZE;
	invoke(ks, KEYSTORE_CMD_GET_PUBLIC_KEY, &op);
	if (op.params[0].tmpref.size != KEYSTORE_PUBLIC_KEY_SIZE)
		errx(1, "unexpected public key size %zu",
		     op.params[0].tmpref.size);

	memcpy(der, p256_spki_header, sizeof(p256_spki_header));
	print_pem(der, sizeof(der));
}

/* Append one 32 byte big-endian integer as a DER INTEGER */
static size_t der_integer(uint8_t *out, const uint8_t *in)
{
	size_t skip = 0, len;

	while (skip < 31 && in[skip] == 0)
		skip++;
	len = 32 - skip;

	out[0] = 0x02;
	if (in[skip] & 0x80) {
		out[1] = len + 1;
		out[2] = 0x00;
		memcpy(out + 3, in + skip, len);
		return len + 3;
	}
	out[1] = len;
	memcpy(out + 2, in + skip, len);
	return len + 2;
}

static void cmd_sign(struct keystore *ks)
{
	uint8_t digest[KEYSTORE_DIGEST_SIZE];
	uint8_t sig[KEYSTORE_SIGNATURE_SIZE];
	uint8_t der[2 + 2 * (3 + 32)];
	TEEC_Operation op;
	size_t len;

	if (fread(digest, 1, sizeof(digest), stdin) != sizeof(digest) ||
	    fgetc(stdin) != EOF)
		errx(1, "expected exactly %d bytes of SHA-256 digest on stdin",
		     KEYSTORE_DIGEST_SIZE);

	memset(&op, 0, sizeof(op));
	op.paramTypes = TEEC_PARAM_TYPES(TEEC_MEMREF_TEMP_INPUT,
					 TEEC_MEMREF_TEMP_OUTPUT,
					 TEEC_NONE, TEEC_NONE);
	op.params[0].tmpref.buffer = digest;
	op.params[0].tmpref.size = sizeof(digest);
	op.params[1].tmpref.buffer = sig;
	op.params[1].tmpref.size = sizeof(sig);
	invoke(ks, KEYSTORE_CMD_SIGN_DIGEST, &op);
	if (op.params[1].tmpref.size != KEYSTORE_SIGNATURE_SIZE)
		errx(1, "unexpected signature size %zu",
		     op.params[1].tmpref.size);

	/* r || s to DER: SEQUENCE { INTEGER r, INTEGER s } */
	len = der_integer(der + 2, sig);
	len += der_integer(der + 2 + len, sig + 32);
	der[0] = 0x30;
	der[1] = len;
	if (fwrite(der, 1, len + 2, stdout) != len + 2)
		err(1, "write");
}

int main(int argc, char *argv[])
{
	struct keystore ks;

	if (argc != 2 ||
	    (strcmp(argv[1], "pubkey") && strcmp(argv[1], "sign"))) {
		fprintf(stderr, "usage: %s pubkey|sign\n", argv[0]);
		return 2;
	}

	keystore_open(&ks);
	if (!strcmp(argv[1], "pubkey"))
		cmd_pubkey(&ks);
	else
		cmd_sign(&ks);
	keystore_close(&ks);
	return 0;
}
