/*
 * securepi-keystore trusted application
 *
 * Holds the device identity key: an ECDSA P-256 key pair generated inside
 * OP-TEE on first use and kept in OP-TEE secure storage. The private key
 * never leaves the secure world. Linux can read the public key and ask for
 * signatures of a digest, nothing else.
 */
#include <string.h>
#include <tee_internal_api.h>

#include <securepi_keystore_ta.h>

#define KEY_BITS	256

static const char key_id[] = "device-identity-key";

/*
 * Open the stored key pair, or generate and store it if there is none yet.
 * Only TEE_DATA_FLAG_ACCESS_READ is granted on the stored object: once it
 * exists it cannot be overwritten or deleted through this TA.
 */
static TEE_Result open_key(TEE_ObjectHandle *key)
{
	TEE_ObjectHandle tmp = TEE_HANDLE_NULL;
	TEE_Attribute curve;
	TEE_Result res;

	res = TEE_OpenPersistentObject(TEE_STORAGE_PRIVATE, key_id,
				       sizeof(key_id) - 1,
				       TEE_DATA_FLAG_ACCESS_READ, key);
	if (res != TEE_ERROR_ITEM_NOT_FOUND)
		return res;

	res = TEE_AllocateTransientObject(TEE_TYPE_ECDSA_KEYPAIR, KEY_BITS,
					  &tmp);
	if (res != TEE_SUCCESS)
		return res;

	TEE_InitValueAttribute(&curve, TEE_ATTR_ECC_CURVE,
			       TEE_ECC_CURVE_NIST_P256, 0);
	res = TEE_GenerateKey(tmp, KEY_BITS, &curve, 1);
	if (res == TEE_SUCCESS)
		res = TEE_CreatePersistentObject(TEE_STORAGE_PRIVATE, key_id,
						 sizeof(key_id) - 1,
						 TEE_DATA_FLAG_ACCESS_READ,
						 tmp, NULL, 0, key);
	if (res == TEE_SUCCESS)
		IMSG("Generated a new device identity key");

	TEE_FreeTransientObject(tmp);
	return res;
}

/* Copy a big-endian coordinate right-aligned into a 32 byte field */
static TEE_Result get_coordinate(TEE_ObjectHandle key, uint32_t attr,
				 uint8_t out[KEY_BITS / 8])
{
	uint8_t buf[KEY_BITS / 8];
	size_t len = sizeof(buf);
	TEE_Result res;

	res = TEE_GetObjectBufferAttribute(key, attr, buf, &len);
	if (res != TEE_SUCCESS)
		return res;

	memset(out, 0, KEY_BITS / 8);
	memcpy(out + KEY_BITS / 8 - len, buf, len);
	return TEE_SUCCESS;
}

static TEE_Result get_public_key(uint32_t param_types, TEE_Param params[4])
{
	const uint32_t exp = TEE_PARAM_TYPES(TEE_PARAM_TYPE_MEMREF_OUTPUT,
					     TEE_PARAM_TYPE_NONE,
					     TEE_PARAM_TYPE_NONE,
					     TEE_PARAM_TYPE_NONE);
	TEE_ObjectHandle key = TEE_HANDLE_NULL;
	uint8_t *out = params[0].memref.buffer;
	TEE_Result res;

	if (param_types != exp)
		return TEE_ERROR_BAD_PARAMETERS;
	if (params[0].memref.size < KEYSTORE_PUBLIC_KEY_SIZE) {
		params[0].memref.size = KEYSTORE_PUBLIC_KEY_SIZE;
		return TEE_ERROR_SHORT_BUFFER;
	}

	res = open_key(&key);
	if (res != TEE_SUCCESS)
		return res;

	out[0] = 0x04;
	res = get_coordinate(key, TEE_ATTR_ECC_PUBLIC_VALUE_X, out + 1);
	if (res == TEE_SUCCESS)
		res = get_coordinate(key, TEE_ATTR_ECC_PUBLIC_VALUE_Y,
				     out + 1 + KEY_BITS / 8);
	if (res == TEE_SUCCESS)
		params[0].memref.size = KEYSTORE_PUBLIC_KEY_SIZE;

	TEE_CloseObject(key);
	return res;
}

static TEE_Result sign_digest(uint32_t param_types, TEE_Param params[4])
{
	const uint32_t exp = TEE_PARAM_TYPES(TEE_PARAM_TYPE_MEMREF_INPUT,
					     TEE_PARAM_TYPE_MEMREF_OUTPUT,
					     TEE_PARAM_TYPE_NONE,
					     TEE_PARAM_TYPE_NONE);
	TEE_OperationHandle op = TEE_HANDLE_NULL;
	TEE_ObjectHandle key = TEE_HANDLE_NULL;
	size_t sig_len = params[1].memref.size;
	TEE_Result res;

	if (param_types != exp)
		return TEE_ERROR_BAD_PARAMETERS;
	if (params[0].memref.size != KEYSTORE_DIGEST_SIZE)
		return TEE_ERROR_BAD_PARAMETERS;
	if (sig_len < KEYSTORE_SIGNATURE_SIZE) {
		params[1].memref.size = KEYSTORE_SIGNATURE_SIZE;
		return TEE_ERROR_SHORT_BUFFER;
	}

	res = open_key(&key);
	if (res != TEE_SUCCESS)
		return res;

	res = TEE_AllocateOperation(&op, TEE_ALG_ECDSA_SHA256, TEE_MODE_SIGN,
				    KEY_BITS);
	if (res == TEE_SUCCESS)
		res = TEE_SetOperationKey(op, key);
	if (res == TEE_SUCCESS)
		res = TEE_AsymmetricSignDigest(op, NULL, 0,
					       params[0].memref.buffer,
					       params[0].memref.size,
					       params[1].memref.buffer,
					       &sig_len);
	if (res == TEE_SUCCESS)
		params[1].memref.size = sig_len;

	if (op != TEE_HANDLE_NULL)
		TEE_FreeOperation(op);
	TEE_CloseObject(key);
	return res;
}

TEE_Result TA_CreateEntryPoint(void)
{
	return TEE_SUCCESS;
}

void TA_DestroyEntryPoint(void)
{
}

TEE_Result TA_OpenSessionEntryPoint(uint32_t param_types,
				    TEE_Param __maybe_unused params[4],
				    void __maybe_unused **session)
{
	if (param_types != TEE_PARAM_TYPES(TEE_PARAM_TYPE_NONE,
					   TEE_PARAM_TYPE_NONE,
					   TEE_PARAM_TYPE_NONE,
					   TEE_PARAM_TYPE_NONE))
		return TEE_ERROR_BAD_PARAMETERS;
	return TEE_SUCCESS;
}

void TA_CloseSessionEntryPoint(void __maybe_unused *session)
{
}

TEE_Result TA_InvokeCommandEntryPoint(void __maybe_unused *session, uint32_t cmd,
				      uint32_t param_types,
				      TEE_Param params[4])
{
	switch (cmd) {
	case KEYSTORE_CMD_GET_PUBLIC_KEY:
		return get_public_key(param_types, params);
	case KEYSTORE_CMD_SIGN_DIGEST:
		return sign_digest(param_types, params);
	default:
		return TEE_ERROR_NOT_SUPPORTED;
	}
}
