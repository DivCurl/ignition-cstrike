/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * With an additional permission for the Half-Life SDK's game libraries (GNU GPL version 3
 * section 7); see LICENSE-EXCEPTION.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.cstrike.server;

/**
 * The network a server's UDP socket is on (server/wasi/net_wasi.c, the {@code net_*} imports):
 * on the gateway, the players' WebSockets, each a virtual IPv4 address. Called on the server's
 * thread, during its frames.
 *
 * <p>Addresses are IPv4 packed into an int ({@code a.b.c.d} as {@code 0xaabbccdd}); ports are in
 * host order.
 */
public interface ServerNet {

    /** A packet for the server. */
    final class Packet {
        public final int ip;
        public final int port;
        public final byte[] data;

        public Packet(int ip, int port, byte[] data) {
            this.ip = ip;
            this.port = port;
            this.data = data;
        }
    }

    /** The server binds its socket: the port it gets (the one asked for, or a free one for 0), or -1. */
    int bind(int port);

    /** The server sends a packet. */
    void send(int ip, int port, byte[] data);

    /** The next packet for the server, or null when there is none. */
    Packet receive();

    /** No network: the server runs, nobody reaches it. */
    ServerNet NONE = new ServerNet() {
        @Override
        public int bind(int port) {
            return port == 0 ? 27015 : port;
        }

        @Override
        public void send(int ip, int port, byte[] data) {
        }

        @Override
        public Packet receive() {
            return null;
        }
    };

    static String format(int ip, int port) {
        return ((ip >>> 24) & 255) + "." + ((ip >>> 16) & 255) + "." + ((ip >>> 8) & 255) + "." + (ip & 255) + ":" + port;
    }
}
