/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries;
 * see LICENSE and LICENSE-EXCEPTION.
 *
 * No user database under WASI: the engine asks for a home folder, and there is none.
 */
#ifndef IGNITION_WASI_PWD_H
#define IGNITION_WASI_PWD_H
#include <sys/types.h>

struct passwd
{
	char *pw_name;
	char *pw_passwd;
	uid_t pw_uid;
	gid_t pw_gid;
	char *pw_gecos;
	char *pw_dir;
	char *pw_shell;
};

static inline struct passwd *getpwuid(uid_t uid) { (void)uid; return 0; }
static inline uid_t geteuid(void) { return 0; }

#endif
