/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries;
 * see LICENSE and LICENSE-EXCEPTION.
 *
 * The platform layer of the server on the gateway (WASI), in place of the engine's POSIX one
 * (sys_posix.c, con_posix.c, whereami.c): no processes, signals or terminal. The clock is WASI's;
 * the console's input lines come from the gateway (the "ignition" imports); its output is the
 * engine's stdout, which the gateway reads.
 */
#include <errno.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include "platform/platform.h"

#define IMPORT(name) __attribute__((import_module("ignition"), import_name(name)))
IMPORT("console_input") int ignition_console_input(char *buf, int max);

void Platform_ShellExecute( const char *path, const char *parms )
{
	(void)path; (void)parms;
}

void Posix_Daemonize( void )
{
}

void Posix_SetupSigtermHandling( void )
{
	// the gateway stops the server ("quit" on the console, or it drops the instance)
}

double Platform_DoubleTime( void )
{
	static qboolean init;
	static time_t start;
	struct timespec ts;

	clock_gettime( CLOCK_MONOTONIC, &ts );
	if( !init )
	{
		start = ts.tv_sec;
		init = true;
	}
	return (double)( ts.tv_sec - start ) + (double)ts.tv_nsec / 1000000000.0;
}

void Platform_Sleep( int msec )
{
	// The gateway calls each frame when it's due; the server never waits inside one
	(void)msec;
}

// The console
void Posix_InitConsole( void )
{
}

void Posix_ShutdownConsole( void )
{
}

void Posix_ConsolePrintBegin( void )
{
}

void Posix_ConsolePrintEnd( const char *msg )
{
	(void)msg;   // already on stdout (Sys_PrintLog)
}

char *Posix_Input( void )
{
	static char line[1024];
	int n = ignition_console_input( line, sizeof( line ) - 1 );

	if( n <= 0 )
		return NULL;
	line[n] = 0;
	return line;
}

// No processes: the engine can't restart itself (Sys_CanRestart says so, from wai_ below)
int execv( const char *path, char *const argv[] )
{
	(void)path; (void)argv;
	errno = ENOSYS;
	return -1;
}

// whereami: the engine's "executable" is the gateway's module; it can't restart itself
int wai_getExecutablePath( char *out, int capacity, int *dirname_length )
{
	(void)out; (void)capacity; (void)dirname_length;
	return -1;
}

int wai_getModulePath( char *out, int capacity, int *dirname_length )
{
	(void)out; (void)capacity; (void)dirname_length;
	return -1;
}
