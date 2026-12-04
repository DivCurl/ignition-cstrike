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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A match WebSocket that pings and never joins the game (limits-check.sh): it opens with a ticket,
 * sends "ping:N" every 2 s as a page does, never a game packet, and prints how it ended.
 *
 *   java spike/metrics/PingSocket.java WS_URL ORIGIN SECONDS
 */
public class PingSocket {
    public static void main(String[] a) throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        String[] why = {"still open"};
        WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder().header("Origin", a[1])
                .buildAsync(URI.create(a[0]), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
                        why[0] = "closed " + code + " " + reason;
                        closed.countDown();
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onBinary(WebSocket w, ByteBuffer data, boolean last) {
                        w.request(1);
                        return null;
                    }

                    @Override
                    public void onError(WebSocket w, Throwable e) {
                        why[0] = "error " + e;
                        closed.countDown();
                    }
                }).join();
        long end = System.currentTimeMillis() + Long.parseLong(a[2]) * 1000;
        for (int n = 0; System.currentTimeMillis() < end && closed.getCount() > 0; n++) {
            ws.sendText("ping:" + n, true);
            closed.await(2, TimeUnit.SECONDS);
        }
        long left = (end - System.currentTimeMillis()) / 1000;
        System.out.println("PingSocket: " + why[0] + (closed.getCount() == 0 ? " (" + left + " s before the end)" : ""));
    }
}
