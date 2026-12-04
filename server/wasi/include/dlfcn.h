/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries;
 * see LICENSE and LICENSE-EXCEPTION.
 *
 * Library loading for the server on the gateway: the gateway's linker loads WebAssembly modules
 * (the filesystem library, the game code) into the server's memory and function table, and finds
 * their symbols, as a dynamic loader would. dladdr names a function from its table slot (the
 * engine's save files store functions by name).
 */
#ifndef IGNITION_WASI_DLFCN_H
#define IGNITION_WASI_DLFCN_H

#define RTLD_LAZY   1
#define RTLD_NOW    2
#define RTLD_NOLOAD 4
#define RTLD_NODELETE 4096
#define RTLD_GLOBAL 256
#define RTLD_LOCAL  0
#define RTLD_NEXT    ((void *)-1)
#define RTLD_DEFAULT ((void *)0)

typedef struct
{
	const char *dli_fname;
	void *dli_fbase;
	const char *dli_sname;
	void *dli_saddr;
} Dl_info;

#define IGNITION_IMPORT(name) __attribute__((import_module("ignition"), import_name(name)))

IGNITION_IMPORT("dlopen")  void *dlopen(const char *file, int mode);
IGNITION_IMPORT("dlsym")   void *dlsym(void *handle, const char *name);
IGNITION_IMPORT("dlclose") int dlclose(void *handle);
IGNITION_IMPORT("dlerror") char *dlerror(void);
IGNITION_IMPORT("dladdr")  int dladdr(const void *addr, Dl_info *info);

#endif
