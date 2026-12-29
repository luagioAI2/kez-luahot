package com.naot.luahot;

import android.util.Log;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal text WebSocket client exposed to Lua as ws.open/send/poll/close.
 * Only transport lives here; every protocol decision stays in the Lua script.
 */
final class LuaWebSocket {
    private static final String TAG = "LuaWs";
    private static final Map<String, LuaWebSocket> ALL = new ConcurrentHashMap<>();
    private static final AtomicInteger SEQ = new AtomicInteger();

    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    private volatile WebSocketClient client;
    private volatile boolean closed;

    private LuaWebSocket() {
    }

    static String open(String url, String userAgent) {
        try {
            final LuaWebSocket h = new LuaWebSocket();
            Map<String, String> headers = new HashMap<>();
            if (userAgent != null && !userAgent.isEmpty()) {
                headers.put("User-Agent", userAgent);
            }
            WebSocketClient c = new WebSocketClient(new URI(url), headers) {
                @Override
                public void onOpen(ServerHandshake handshake) {
                    Log.i(TAG, "onOpen");
                    h.events.offer("open ");
                }

                @Override
                public void onMessage(String message) {
                    h.events.offer("message " + (message == null ? "" : message));
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    Log.i(TAG, "onClose " + code + " " + reason);
                    h.closed = true;
                    h.events.offer("closed " + code + " " + (reason == null ? "" : reason));
                }

                @Override
                public void onError(Exception ex) {
                    Log.w(TAG, "onError", ex);
                    h.events.offer("error " + (ex == null ? "unknown" : ex.getMessage()));
                }
            };
            c.setConnectionLostTimeout(60);
            h.client = c;
            String id = "ws" + SEQ.incrementAndGet();
            ALL.put(id, h);
            c.connect();
            Log.i(TAG, "open " + url + " id=" + id);
            return id;
        } catch (Throwable t) {
            Log.w(TAG, "open failed", t);
            throw new org.luaj.vm2.LuaError("ws.open failed: " + t);
        }
    }

    static boolean send(String id, String text) {
        LuaWebSocket h = ALL.get(id);
        if (h == null || h.client == null || !h.client.isOpen()) {
            return false;
        }
        try {
            h.client.send(text);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "send failed", t);
            return false;
        }
    }

    /** Returns "type value" or null. */
    static String poll(String id, long timeoutMs) {
        LuaWebSocket h = ALL.get(id);
        if (h == null) {
            return null;
        }
        try {
            if (timeoutMs <= 0) {
                return h.events.poll();
            }
            return h.events.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    static boolean isOpen(String id) {
        LuaWebSocket h = ALL.get(id);
        return h != null && h.client != null && h.client.isOpen();
    }

    static void close(String id) {
        LuaWebSocket h = ALL.get(id);
        if (h == null) {
            return;
        }
        h.closed = true;
        try {
            if (h.client != null) {
                h.client.close();
            }
        } catch (Throwable ignored) {
        }
        ALL.remove(id);
    }
}
