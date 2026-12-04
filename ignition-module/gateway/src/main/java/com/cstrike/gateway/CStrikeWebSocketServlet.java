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

package com.cstrike.gateway;

import com.cstrike.server.GameServer;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServlet;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServletFactory;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;

/**
 * /system/cstrike-ws?ticket=T: one WebSocket per play page in a match, each binary message one
 * game packet, both ways. The ticket comes from /system/cstrike/mp/ticket (that servlet's path
 * has the browser's cookies, this one's doesn't): it names the match and the browser, once, for a
 * minute. Text messages "ping:T" are answered "pong:T", for the page's round trip.
 */
public class CStrikeWebSocketServlet extends JettyWebSocketServlet {

    private static final Logger logger = LoggerFactory.getLogger("CStrike.WebSocket");

    /**
     * Ignition's addServlet() wraps requests in HttpServletRequestWrapper; Jetty 12's WebSocket
     * upgrade needs the raw request to reach the HTTP channel.
     */
    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        HttpServletRequest unwrapped = req;
        while (unwrapped instanceof HttpServletRequestWrapper) {
            unwrapped = (HttpServletRequest) ((HttpServletRequestWrapper) unwrapped).getRequest();
        }
        super.service(unwrapped, resp);
    }

    @Override
    protected void configure(JettyWebSocketServletFactory factory) {
        // A page pings every 2 s while it's open (and sends its moves when in the game), so 2
        // minutes without anything means it's gone: its link (and its name in the matches list)
        // goes then, not after a long wait; a page hidden while it loads opens a new one
        factory.setIdleTimeout(Duration.ofMinutes(2));
        // A game packet from a browser is a few KB at most; the engine stops reading packets for
        // the frame at one of 64 KB or more (every player's wait): far below that
        factory.setMaxBinaryMessageSize(16 * 1024);
        factory.setCreator((req, resp) -> {
            // A browser's WebSocket always says where its page came from: only this gateway's
            // pages connect (a script without an Origin, or another site's page, is refused)
            jakarta.servlet.http.HttpServletRequest http = req.getHttpServletRequest();
            if (!CStrikeServlet.originIsHere(http, http.getHeader("Origin"))) {
                try {
                    resp.sendForbidden("Open the match from the start page.");
                } catch (IOException e) {
                    // the connection is gone anyway
                }
                return null;
            }
            CStrikeModule m = GatewayHook.getModule();
            CStrikeModule.Ticket t = m == null ? null : m.useTicket(req.getHttpServletRequest().getParameter("ticket"));
            Handler h = new Handler(t);
            h.where = m == null ? null : m.connections.where(req.getHttpServletRequest());   // for the connection log
            return h;
        });
    }

    @WebSocket
    public static class Handler implements GameServer.Sink {
        private final CStrikeModule.Ticket ticket;
        private volatile Session ws;
        private volatile GameServer.Link link;
        /** The socket has closed: a link made as it closed is undone */
        private volatile boolean gone;
        /** Where the page connected from, and its connection in the connection log (null: not recorded) */
        volatile ConnectionLog.Where where;
        private volatile String logged;

        Handler(CStrikeModule.Ticket ticket) {
            this.ticket = ticket;
        }

        @OnWebSocketOpen
        public void onOpen(Session session) {
            ws = session;
            CStrikeModule m = GatewayHook.getModule();
            GameServer g = m == null || ticket == null ? null : m.games().find(ticket.match);
            if (ticket == null) {
                close("Open the match from the start page.");
            } else if (g == null || g.ended()) {
                close("This match has ended. Start or join another from the start page.");
            } else {
                try {
                    link = g.attach(this, ticket.browser, ticket.name);
                } catch (IllegalStateException e) {
                    close(e.getMessage());
                    return;
                }
                if (gone) {   // closed while it attached: onClose found no link to undo
                    unlink();
                } else if (link == null) {
                    close("This match has ended.");
                } else {
                    // whose stats this address's player counts for (null: anonymous)
                    m.events.linked(g.id(), link.address(), ticket.player, ticket.playerName);
                    if (where != null) {
                        logged = m.connections.opened(ticket.browser, ticket.name, !ticket.playerName.isEmpty(), g.id(),
                                g.options().map, where);
                        if (gone) {   // closed meanwhile
                            unlink();
                        }
                    }
                    logger.debug("Counter-Strike: {} joined match {} as {}", ticket.name, g.id(), link.address());
                }
            }
        }

        /** Packets handed to Jetty and not yet written to the page's connection */
        private final java.util.concurrent.atomic.AtomicInteger unsent = new java.util.concurrent.atomic.AtomicInteger();
        private final Callback sent = Callback.from(unsent::decrementAndGet, e -> unsent.decrementAndGet());
        /**
         * About 2 s of the match's packets. A connection that stalls (a lost TCP segment resent,
         * a Wi-Fi hiccup) stops taking them, and once the operating system's own send buffer is
         * full they wait here; past this many, newer ones are dropped rather than queued, as the
         * game's own network (UDP) would lose them: its channel resends what must arrive. Before,
         * the socket was closed at 512, which cost the page a reconnect. The socket stays open: a
         * page that is really gone is found by the idle timeout, or by its own watchdog.
         */
        static final int MAX_UNSENT = 64;
        /** Packets dropped for a backed-up connection, over the socket's life */
        private final java.util.concurrent.atomic.AtomicLong dropped = new java.util.concurrent.atomic.AtomicLong();

        /** A packet from the match to this page. Called on the match's thread: never waits. */
        @Override
        public void send(byte[] packet) {
            Session s = ws;
            if (s != null && s.isOpen() && room()) {
                s.sendBinary(ByteBuffer.wrap(packet), sent);
            }
        }

        /**
         * Counts one more frame for the page (the match's packets and the replies to its pings
         * alike), unless {@link #MAX_UNSENT} are waiting already: then the frame is dropped.
         */
        private boolean room() {
            if (unsent.incrementAndGet() <= MAX_UNSENT) {
                return true;
            }
            unsent.decrementAndGet();
            dropped.incrementAndGet();
            return false;
        }

        /** The match ended, or another tab took this browser's place: the page shows why. */
        @Override
        public void close(String reason) {
            Session s = ws;
            if (s != null && s.isOpen()) {
                s.close(4000, reason, Callback.NOOP);
            }
        }

        /** When the last ping was answered: the page pings every 2 s; faster ones aren't answered */
        private long lastPong;

        @OnWebSocketMessage
        public void onText(String message) {
            Session s = ws;
            long now = System.nanoTime();
            if (s != null && message != null && message.startsWith("ping:") && message.length() < 40
                    && now - lastPong > 500_000_000L && room()) {
                lastPong = now;
                s.sendText("pong:" + message.substring(5), sent);
            }
        }

        @OnWebSocketMessage
        public void onBinary(ByteBuffer payload, Callback callback) {
            GameServer.Link l = link;
            if (l != null) {
                byte[] data = new byte[payload.remaining()];
                payload.get(data);
                l.fromClient(data);
            }
            callback.succeed();
        }

        @OnWebSocketClose
        public void onClose(int status, String reason) {
            gone = true;
            unlink();
        }

        @OnWebSocketError
        public void onError(Throwable cause) {
            logger.debug("Counter-Strike WebSocket error: {}", cause.getMessage());
            gone = true;
            unlink();
        }

        private void unlink() {
            long d = dropped.getAndSet(0);
            if (d > 0) {
                logger.debug("Counter-Strike: {} packets dropped for a backed-up connection", d);
            }
            String c = logged;
            logged = null;
            CStrikeModule m = GatewayHook.getModule();
            if (c != null && m != null) {
                m.connections.closed(c);
            }
            GameServer.Link l = link;
            link = null;
            if (l != null) {
                l.close();
            }
        }
    }
}
