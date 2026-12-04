/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries;
 * see LICENSE and LICENSE-EXCEPTION.
 *
 * Included first into the engine's network sources (net_ws.c, the HTTP client, the remote
 * console) when built for the gateway: their socket calls go to net_wasi.c's, which carry UDP
 * through the gateway. The system headers come first, unrenamed (libc's own functions keep their
 * names); the rest of the engine is untouched.
 */
#ifndef IGNITION_NET_REDIRECT_H
#define IGNITION_NET_REDIRECT_H

#include <sys/types.h>
#include <sys/socket.h>
#include <sys/select.h>
#include <sys/ioctl.h>
#include <netinet/in.h>
#include <fcntl.h>
#include <unistd.h>

// Options WASI preview 1's headers leave out (Linux's numbers; net_wasi.c accepts any)
#ifndef SO_REUSEADDR
#define SO_REUSEADDR 2
#endif
#ifndef SO_ERROR
#define SO_ERROR 4
#endif
#ifndef SO_BROADCAST
#define SO_BROADCAST 6
#endif
#ifndef SO_RCVTIMEO
#define SO_RCVTIMEO 20
#endif

int ignition_socket(int domain, int type, int protocol);
int ignition_bind(int fd, const struct sockaddr *addr, socklen_t len);
int ignition_connect(int fd, const struct sockaddr *addr, socklen_t len);
int ignition_listen(int fd, int backlog);
int ignition_accept(int fd, struct sockaddr *addr, socklen_t *len);
ssize_t ignition_send(int fd, const void *buf, size_t len, int flags);
ssize_t ignition_recv(int fd, void *buf, size_t len, int flags);
ssize_t ignition_sendto(int fd, const void *buf, size_t len, int flags, const struct sockaddr *to, socklen_t tolen);
ssize_t ignition_recvfrom(int fd, void *buf, size_t len, int flags, struct sockaddr *from, socklen_t *fromlen);
int ignition_setsockopt(int fd, int level, int name, const void *value, socklen_t len);
int ignition_getsockopt(int fd, int level, int name, void *value, socklen_t *len);
int ignition_getsockname(int fd, struct sockaddr *addr, socklen_t *len);
int ignition_select(int n, fd_set *r, fd_set *w, fd_set *e, struct timeval *t);
int ignition_ioctl(int fd, int request, ...);
int ignition_fcntl(int fd, int cmd, ...);
int ignition_close(int fd);
int ignition_gethostname(char *name, size_t len);

#define socket      ignition_socket
#define bind        ignition_bind
#define connect     ignition_connect
#define listen      ignition_listen
#define accept      ignition_accept
#define send        ignition_send
#define recv        ignition_recv
#define sendto      ignition_sendto
#define recvfrom    ignition_recvfrom
#define setsockopt  ignition_setsockopt
#define getsockopt  ignition_getsockopt
#define getsockname ignition_getsockname
#define select      ignition_select
#define ioctl       ignition_ioctl
#define fcntl       ignition_fcntl
#define close       ignition_close
#define gethostname ignition_gethostname

#endif
