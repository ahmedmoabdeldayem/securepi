/*
 * Properties of the securepi-keystore trusted application. The TA dev kit
 * requires this file name.
 */
#ifndef USER_TA_HEADER_DEFINES_H
#define USER_TA_HEADER_DEFINES_H

#include <securepi_keystore_ta.h>

#define TA_UUID			TA_SECUREPI_KEYSTORE_UUID

/* One instance shared by all sessions, kept loaded between sessions */
#define TA_FLAGS		(TA_FLAG_SINGLE_INSTANCE | \
				 TA_FLAG_MULTI_SESSION | \
				 TA_FLAG_INSTANCE_KEEP_ALIVE)

#define TA_STACK_SIZE		(4 * 1024)
#define TA_DATA_SIZE		(32 * 1024)

#define TA_VERSION		"1.0"
#define TA_DESCRIPTION		"SecurePi device identity key"

#endif /* USER_TA_HEADER_DEFINES_H */
