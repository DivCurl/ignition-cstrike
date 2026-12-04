/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries;
 * see LICENSE and LICENSE-EXCEPTION.
 *
 * Sockets for the server on the gateway. WASI (preview 1) has no sockets of its own: the
 * server's UDP socket is the gateway's (the "ignition" imports), which hands it the packets of
 * the players' WebSockets, each player a virtual IPv4 address. TCP (the HTTP client, the remote
 * console) is refused. The engine's network sources call these through net_redirect.h.
 *
 * Imports (addresses IPv4 in host order, 0xaabbccdd; ports in host order):
 *   net_bind(port) -> the port bound (the one asked, or one chosen for 0), or -1
 *   net_send(ip, port, data, len) -> len, or -1
 *   net_recv(buf, max, *ip, *port) -> the packet's length, or -1 when there is none
 */
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/select.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include "include/netdb.h"

#define IMPORT(name) __attribute__((import_module("ignition"), import_name(name)))
IMPORT("net_bind") int ignition_net_bind(int port);
IMPORT("net_send") int ignition_net_send(unsigned ip, int port, const void *data, int len);
IMPORT("net_recv") int ignition_net_recv(void *buf, int max, unsigned *ip, int *port);

// Socket numbers well above WASI's file descriptors (which start at 3 and stay small)
#define SOCK_BASE 0x4000
#define MAX_SOCKS 4
static struct { int used, port; } socks[MAX_SOCKS];

static int sock_index(int fd)
{
	int i = fd - SOCK_BASE;
	return i >= 0 && i < MAX_SOCKS && socks[i].used ? i : -1;
}

int ignition_socket(int domain, int type, int protocol)
{
	(void)protocol;
	if (domain != AF_INET) { errno = EAFNOSUPPORT; return -1; }
	if ((type & 0xff) != SOCK_DGRAM) { errno = EPROTONOSUPPORT; return -1; }
	for (int i = 0; i < MAX_SOCKS; i++)
		if (!socks[i].used) { socks[i].used = 1; socks[i].port = 0; return SOCK_BASE + i; }
	errno = EMFILE;
	return -1;
}

int ignition_bind(int fd, const struct sockaddr *addr, socklen_t len)
{
	int i = sock_index(fd);
	if (i < 0) { errno = EBADF; return -1; }
	if (len < (socklen_t)sizeof(struct sockaddr_in) || addr->sa_family != AF_INET) { errno = EAFNOSUPPORT; return -1; }
	int port = ignition_net_bind(ntohs(((const struct sockaddr_in *)addr)->sin_port));
	if (port < 0) { errno = EADDRINUSE; return -1; }
	socks[i].port = port;
	return 0;
}

ssize_t ignition_sendto(int fd, const void *buf, size_t len, int flags, const struct sockaddr *to, socklen_t tolen)
{
	(void)flags;
	if (sock_index(fd) < 0) { errno = EBADF; return -1; }
	if (!to || tolen < (socklen_t)sizeof(struct sockaddr_in) || to->sa_family != AF_INET) { errno = EAFNOSUPPORT; return -1; }
	const struct sockaddr_in *in = (const struct sockaddr_in *)to;
	return ignition_net_send(ntohl(in->sin_addr.s_addr), ntohs(in->sin_port), buf, (int)len);
}

ssize_t ignition_recvfrom(int fd, void *buf, size_t len, int flags, struct sockaddr *from, socklen_t *fromlen)
{
	(void)flags;
	if (sock_index(fd) < 0) { errno = EBADF; return -1; }
	unsigned ip = 0;
	int port = 0;
	int n = ignition_net_recv(buf, (int)len, &ip, &port);
	if (n < 0) { errno = EWOULDBLOCK; return -1; }
	if (from && fromlen && *fromlen >= (socklen_t)sizeof(struct sockaddr_in))
	{
		struct sockaddr_in *in = (struct sockaddr_in *)from;
		memset(in, 0, sizeof(*in));
		in->sin_family = AF_INET;
		in->sin_port = htons((unsigned short)port);
		in->sin_addr.s_addr = htonl(ip);
		*fromlen = sizeof(*in);
	}
	return n;
}

int ignition_getsockname(int fd, struct sockaddr *addr, socklen_t *len)
{
	int i = sock_index(fd);
	if (i < 0) { errno = EBADF; return -1; }
	if (!addr || !len || *len < (socklen_t)sizeof(struct sockaddr_in)) { errno = EINVAL; return -1; }
	struct sockaddr_in *in = (struct sockaddr_in *)addr;
	memset(in, 0, sizeof(*in));
	in->sin_family = AF_INET;
	in->sin_port = htons((unsigned short)socks[i].port);
	*len = sizeof(*in);
	return 0;
}

// Options: the gateway's socket is non-blocking and needs none
int ignition_setsockopt(int fd, int level, int name, const void *value, socklen_t len)
{
	(void)level; (void)name; (void)value; (void)len;
	if (sock_index(fd) < 0) { errno = EBADF; return -1; }
	return 0;
}

int ignition_getsockopt(int fd, int level, int name, void *value, socklen_t *len)
{
	(void)level; (void)name;
	if (sock_index(fd) < 0) { errno = EBADF; return -1; }
	if (value && len && *len >= (socklen_t)sizeof(int)) { *(int *)value = 0; *len = sizeof(int); }
	return 0;
}

int ignition_ioctl(int fd, int request, ...)
{
	(void)request;
	if (sock_index(fd) < 0) { errno = ENOTTY; return -1; }
	return 0;   // FIONBIO: already non-blocking
}

int ignition_fcntl(int fd, int cmd, ...)
{
	if (sock_index(fd) >= 0)
		return cmd == F_GETFL ? O_RDWR | O_NONBLOCK : 0;
	va_list ap;
	va_start(ap, cmd);
	int arg = va_arg(ap, int);
	va_end(ap);
	return fcntl(fd, cmd, arg);   // a file: libc's (this file isn't redirected)
}

int ignition_close(int fd)
{
	int i = sock_index(fd);
	if (i < 0)
		return close(fd);
	socks[i].used = 0;
	return 0;
}

// TCP (the HTTP client, the remote console): not on the gateway
int ignition_connect(int fd, const struct sockaddr *addr, socklen_t len) { (void)fd; (void)addr; (void)len; errno = ENETUNREACH; return -1; }
int ignition_listen(int fd, int backlog) { (void)fd; (void)backlog; errno = EOPNOTSUPP; return -1; }
int ignition_accept(int fd, struct sockaddr *addr, socklen_t *len) { (void)fd; (void)addr; (void)len; errno = EOPNOTSUPP; return -1; }
ssize_t ignition_send(int fd, const void *buf, size_t len, int flags) { (void)fd; (void)buf; (void)len; (void)flags; errno = ENOTCONN; return -1; }
ssize_t ignition_recv(int fd, void *buf, size_t len, int flags) { (void)fd; (void)buf; (void)len; (void)flags; errno = ENOTCONN; return -1; }

int ignition_select(int n, fd_set *r, fd_set *w, fd_set *e, struct timeval *t)
{
	(void)n; (void)t;
	if (r) FD_ZERO(r);
	if (w) FD_ZERO(w);
	if (e) FD_ZERO(e);
	return 0;
}

int ignition_gethostname(char *name, size_t len)
{
	// a name getaddrinfo here resolves (numeric addresses and "localhost" only)
	if (len < 10) { errno = ENAMETOOLONG; return -1; }
	strcpy(name, "localhost");
	return 0;
}

// Numeric IPv4 addresses only ("localhost" too)
int getaddrinfo(const char *node, const char *service, const struct addrinfo *hints, struct addrinfo **res)
{
	struct in_addr a;
	if (hints && hints->ai_family != AF_UNSPEC && hints->ai_family != AF_INET)
		return EAI_FAMILY;
	if (!node || !strcmp(node, "localhost"))
		a.s_addr = htonl(node ? INADDR_LOOPBACK : INADDR_ANY);
	else if (inet_pton(AF_INET, node, &a) != 1)
		return EAI_NONAME;
	struct entry { struct addrinfo ai; struct sockaddr_in in; } *r = calloc(1, sizeof(struct entry));
	if (!r)
		return EAI_MEMORY;
	r->in.sin_family = AF_INET;
	r->in.sin_addr = a;
	r->in.sin_port = htons(service ? (unsigned short)atoi(service) : 0);
	r->ai.ai_family = AF_INET;
	r->ai.ai_socktype = hints ? hints->ai_socktype : SOCK_DGRAM;
	r->ai.ai_protocol = hints ? hints->ai_protocol : 0;
	r->ai.ai_addrlen = sizeof(r->in);
	r->ai.ai_addr = (struct sockaddr *)&r->in;
	*res = &r->ai;
	return 0;
}

void freeaddrinfo(struct addrinfo *res)
{
	free(res);   // one allocation holds the entry and its address
}

const char *gai_strerror(int code)
{
	return code == EAI_NONAME ? "name not known (numeric addresses only)" : code == EAI_FAMILY ? "IPv4 only" : "lookup failed";
}

struct hostent *gethostbyname(const char *name)
{
	(void)name;
	return 0;
}
