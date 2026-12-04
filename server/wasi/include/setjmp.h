/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries;
 * see LICENSE and LICENSE-EXCEPTION.
 *
 * setjmp/longjmp for the server on the gateway, without WebAssembly's exception handling. The
 * engine jumps out of a frame on an error (Host_AbortCurrentFrame) and back into Host_Main on
 * quitting. Here the gateway calls each frame and Host_Main, so a longjmp asks the gateway to
 * unwind to that call (it throws on the Java side and restores the stack pointer), and setjmp
 * always returns 0: execution never comes back to it.
 */
#ifndef IGNITION_WASI_SETJMP_H
#define IGNITION_WASI_SETJMP_H

typedef int jmp_buf[1];

__attribute__((import_module("ignition"), import_name("longjmp"), noreturn))
void ignition_longjmp(void *buf, int value);

#define setjmp(buf) 0
#define longjmp(buf, value) ignition_longjmp((void *)(buf), (value))

#endif
