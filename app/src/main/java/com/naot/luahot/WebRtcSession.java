package com.naot.luahot;

import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Device-side WebRTC session.
 *
 * Native responsibilities are deliberately limited to transport: MediaProjection
 * capture, WebRTC/ICE/SDP, DataChannel delivery and session state events. The
 * remote input is forwarded as raw text lines to the Lua bridge; Lua decides what
 * a sequence of down/move/up events means and performs the accessibility call.
 *
 * Signaling is non-trickle: both sides wait for ICE gathering to complete and
 * carry candidates inside the SDP.
 */
final class WebRtcSession {

    interface Listener {
        void onSessionFatal();
    }

    private static final String TAG = "LuaWebRtc";
    private static final long ICE_FALLBACK_MS = 3000L;
    private static final String ROLE_DEVICE = "device";
    private static final String ROLE_AGENT = "agent";

    private static boolean webRtcInitialized;

    private final Context appContext;
    private final Intent consentData;
    private final String signalUrl;
    private final String room;
    private final List<PeerConnection.IceServer> iceServers;
    private final WebRtcBridge bridge;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean fatalScheduled = new AtomicBoolean(false);

    private EglBase eglBase;
    private PeerConnectionFactory factory;
    private SurfaceTextureHelper surfaceTextureHelper;
    private ScreenCapturerAndroid capturer;
    private VideoSource videoSource;
    private VideoTrack videoTrack;

    private PeerConnection peerConnection;
    private DataChannel dataChannel;
    private SignalSocket signalSocket;
    private volatile int peerGeneration = 0;

    private volatile boolean captureStarted = false;
    private volatile boolean signalJoined = false;
    private volatile boolean agentPresent = false;
    private volatile boolean localDescriptionSet = false;
    private volatile boolean iceGatheringComplete = false;
    private volatile boolean offerStarted = false;
    private volatile boolean offerSent = false;
    private volatile boolean signalingClosing = false;
    private int candidateRetries = 0;
    private boolean candidateRetryPending = false;

    WebRtcSession(Context context, Intent consentData, String signalUrl, String room,
                  String iceServersJson, WebRtcBridge bridge, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.consentData = consentData;
        this.signalUrl = signalUrl;
        this.room = room;
        this.iceServers = parseIceServers(iceServersJson);
        this.bridge = bridge;
        this.listener = listener;
    }

    private static List<PeerConnection.IceServer> parseIceServers(String json) {
        List<PeerConnection.IceServer> servers = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) {
            return servers;
        }
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                List<String> urls = new ArrayList<>();
                Object urlsValue = item.opt("urls");
                if (urlsValue instanceof JSONArray) {
                    JSONArray list = (JSONArray) urlsValue;
                    for (int j = 0; j < list.length(); j++) {
                        String url = list.optString(j, "");
                        if (!url.isEmpty()) {
                            urls.add(url);
                        }
                    }
                } else if (urlsValue instanceof String && !((String) urlsValue).isEmpty()) {
                    urls.add((String) urlsValue);
                }
                String legacyUrl = item.optString("url", "");
                if (urls.isEmpty() && !legacyUrl.isEmpty()) {
                    urls.add(legacyUrl);
                }
                if (urls.isEmpty()) {
                    continue;
                }
                String username = item.optString("username", "");
                String credential = item.optString("credential", "");
                if (credential.isEmpty()) {
                    credential = item.optString("password", "");
                }
                PeerConnection.IceServer.Builder builder =
                        PeerConnection.IceServer.builder(urls);
                if (!username.isEmpty() || !credential.isEmpty()) {
                    builder.setUsername(username);
                    builder.setPassword(credential);
                }
                servers.add(builder.createIceServer());
            }
        } catch (Exception e) {
            // Do not include e.getMessage(): org.json includes the raw value,
            // which may contain TURN credentials, in its exception message.
            throw new IllegalArgumentException("ICE 服务器配置无效，请检查 RTCIceServer JSON 数组");
        }
        return servers;
    }

    private static void ensureInitialized(Context context) {
        synchronized (WebRtcSession.class) {
            if (webRtcInitialized) {
                return;
            }
            PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context)
                            .createInitializationOptions());
            webRtcInitialized = true;
        }
    }

    /** Called on the service main thread after startForeground(). */
    void start() {
        ensureInitialized(appContext);

        eglBase = EglBase.create();
        factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(
                        new DefaultVideoEncoderFactory(eglBase.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(
                        new DefaultVideoDecoderFactory(eglBase.getEglBaseContext()))
                .createPeerConnectionFactory();
        if (factory == null) {
            throw new IllegalStateException("PeerConnectionFactory 创建失败");
        }

        videoSource = factory.createVideoSource(true);
        videoTrack = factory.createVideoTrack("screen", videoSource);
        surfaceTextureHelper = SurfaceTextureHelper.create(
                "ScreenCapture", eglBase.getEglBaseContext());
        if (surfaceTextureHelper == null) {
            throw new IllegalStateException("SurfaceTextureHelper 创建失败");
        }

        capturer = new ScreenCapturerAndroid(consentData, new MediaProjection.Callback() {
            @Override
            public void onStop() {
                handleFatal("系统停止了屏幕共享");
            }
        });
        capturer.initialize(surfaceTextureHelper, appContext, videoSource.getCapturerObserver());
        DisplayMetrics metrics = appContext.getResources().getDisplayMetrics();
        // ScreenCapturerAndroid calls MediaProjectionManager.getMediaProjection() here.
        // WebRtcShareService has already called startForeground(mediaProjection).
        capturer.startCapture(metrics.widthPixels, metrics.heightPixels, 30);
        captureStarted = true;
        bridge.emit("state", "capture_started");

        // Create the PeerConnection before signaling/offering so WebRTC's
        // NetworkMonitor has time to discover the active network. Creating it
        // lazily when the agent joins can make ICE gathering finish instantly
        // with zero candidates on a freshly started network monitor.
        if (!createPeerConnectionLocked()) {
            throw new IllegalStateException("WebRTC PeerConnection 初始化失败");
        }

        try {
            signalSocket = new SignalSocket(new URI(signalUrl));
            signalSocket.setConnectionLostTimeout(30);
            signalSocket.connect();
            bridge.emit("state", "signaling_connecting");
        } catch (Throwable t) {
            throw new IllegalStateException("信令连接启动失败: " + t.getMessage(), t);
        }
    }

    private synchronized boolean createPeerConnectionLocked() {
        if (closed.get()) {
            return false;
        }
        if (peerConnection != null) {
            return true;
        }
        if (factory == null || videoTrack == null) {
            return false;
        }

        final int gen = ++peerGeneration;
        PeerConnection.RTCConfiguration config =
                new PeerConnection.RTCConfiguration(iceServers);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        config.continualGatheringPolicy =
                PeerConnection.ContinualGatheringPolicy.GATHER_ONCE;

        PeerConnection pc;
        try {
            pc = factory.createPeerConnection(config, new SessionPeerObserver(gen));
        } catch (Throwable t) {
            handleFatal("创建 PeerConnection 异常: " + t.getMessage());
            return false;
        }
        if (pc == null) {
            handleFatal("创建 PeerConnection 失败");
            return false;
        }

        peerConnection = pc;
        localDescriptionSet = false;
        iceGatheringComplete = false;
        offerStarted = false;
        offerSent = false;
        candidateRetries = 0;
        candidateRetryPending = false;
        try {
            pc.addTrack(videoTrack, Collections.singletonList("screen"));
            dataChannel = pc.createDataChannel("control", new DataChannel.Init());
            if (dataChannel == null) {
                handleFatal("创建 control DataChannel 失败");
                return false;
            }
            dataChannel.registerObserver(new SessionDataChannelObserver(gen));
        } catch (Throwable t) {
            handleFatal("准备 PeerConnection 异常: " + t.getMessage());
            return false;
        }
        bridge.emit("state", "peer_ready");
        return true;
    }

    private synchronized void maybeCreateOffer() {
        if (closed.get() || !captureStarted || !signalJoined || !agentPresent) {
            return;
        }
        if (signalSocket == null || signalingClosing) {
            return;
        }
        if (peerConnection == null) {
            if (!createPeerConnectionLocked()) {
                return;
            }
        }
        if (offerStarted || offerSent || peerConnection == null) {
            return;
        }

        final int gen = peerGeneration;
        offerStarted = true;
        try {
            peerConnection.createOffer(
                    new OfferSdpObserver(gen, peerConnection), new MediaConstraints());
            bridge.emit("state", "offer_creating");
        } catch (Throwable t) {
            handleFatal("创建 offer 异常: " + t.getMessage());
        }
    }

    private synchronized void onLocalDescriptionSet(int gen) {
        if (closed.get() || gen != peerGeneration || peerConnection == null) {
            return;
        }
        localDescriptionSet = true;
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                onIceGatheringComplete(gen);
            }
        }, ICE_FALLBACK_MS);
        maybeSendOfferLocked(gen);
    }

    private synchronized void onIceGatheringComplete(int gen) {
        if (closed.get() || gen != peerGeneration || peerConnection == null) {
            return;
        }
        iceGatheringComplete = true;
        maybeSendOfferLocked(gen);
    }

    private void maybeSendOfferLocked(int gen) {
        if (closed.get() || gen != peerGeneration || peerConnection == null) {
            return;
        }
        if (offerSent || !localDescriptionSet || !iceGatheringComplete) {
            return;
        }
        SignalSocket ws = signalSocket;
        if (ws == null) {
            return;
        }
        SessionDescription local = peerConnection.getLocalDescription();
        if (local == null) {
            return;
        }
        if (!local.description.contains("a=candidate:")) {
            if (candidateRetryPending) {
                return;
            }
            if (candidateRetries >= 10) {
                handleFatal("本地 SDP 没有 ICE 候选，可能没有可用网络");
                return;
            }
            candidateRetryPending = true;
            candidateRetries++;
            if (candidateRetries == 1) {
                bridge.emit("state", "waiting_local_candidates");
            }
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    synchronized (WebRtcSession.this) {
                        candidateRetryPending = false;
                    }
                    onIceGatheringComplete(gen);
                }
            }, 500L);
            return;
        }
        candidateRetries = 0;
        try {
            JSONObject msg = new JSONObject();
            msg.put("type", "offer");
            msg.put("sdp", local.description);
            ws.send(msg.toString());
            offerSent = true;
            bridge.emit("state", "offer_sent");
        } catch (Throwable t) {
            handleFatal("发送 offer 失败: " + t.getMessage());
        }
    }

    private void applyRemoteAnswer(String sdp) {
        if (sdp == null || sdp.isEmpty()) {
            handleFatal("收到空的 SDP answer");
            return;
        }
        final PeerConnection pc;
        final int gen;
        synchronized (this) {
            if (closed.get() || peerConnection == null) {
                return;
            }
            pc = peerConnection;
            gen = peerGeneration;
        }
        try {
            pc.setRemoteDescription(new RemoteAnswerSdpObserver(gen),
                    new SessionDescription(SessionDescription.Type.ANSWER, sdp));
        } catch (Throwable t) {
            handleFatalIfCurrent(gen, "setRemoteDescription 异常: " + t.getMessage());
        }
    }

    private void onSignalMessage(String raw) {
        try {
            JSONObject msg = new JSONObject(raw);
            String type = msg.optString("type");
            if ("joined".equals(type)) {
                synchronized (this) {
                    if (closed.get()) {
                        return;
                    }
                    signalJoined = true;
                    agentPresent = hasPeer(msg.optJSONArray("peers"), ROLE_AGENT);
                    bridge.emit("state", "signaling_joined");
                    if (agentPresent) {
                        maybeCreateOffer();
                    }
                }
            } else if ("peer-joined".equals(type)) {
                if (ROLE_AGENT.equals(msg.optString("role"))) {
                    synchronized (this) {
                        if (closed.get()) {
                            return;
                        }
                        agentPresent = true;
                        bridge.emit("state", "agent_joined");
                        maybeCreateOffer();
                    }
                }
            } else if ("peer-left".equals(type)) {
                if (ROLE_AGENT.equals(msg.optString("role"))) {
                    synchronized (this) {
                        if (closed.get()) {
                            return;
                        }
                        agentPresent = false;
                        closePeerOnly();
                        bridge.emit("state", "agent_left");
                    }
                }
            } else if ("answer".equals(type)) {
                applyRemoteAnswer(msg.optString("sdp"));
            } else if ("error".equals(type)) {
                handleFatal("信令错误: " + msg.optString("message"));
            }
        } catch (Throwable t) {
            handleFatal("解析信令消息失败: " + t.getMessage());
        }
    }

    private static boolean hasPeer(JSONArray peers, String role) {
        if (peers == null) {
            return false;
        }
        for (int i = 0; i < peers.length(); i++) {
            if (role.equals(peers.optString(i))) {
                return true;
            }
        }
        return false;
    }

    private synchronized void closePeerOnly() {
        peerGeneration++;
        DataChannel dc = dataChannel;
        dataChannel = null;
        if (dc != null) {
            try {
                dc.unregisterObserver();
            } catch (Throwable ignored) {
            }
            try {
                dc.close();
            } catch (Throwable ignored) {
            }
            try {
                dc.dispose();
            } catch (Throwable ignored) {
            }
        }
        PeerConnection pc = peerConnection;
        peerConnection = null;
        if (pc != null) {
            try {
                pc.close();
            } catch (Throwable ignored) {
            }
            try {
                pc.dispose();
            } catch (Throwable ignored) {
            }
        }
        localDescriptionSet = false;
        iceGatheringComplete = false;
        offerStarted = false;
        offerSent = false;
        candidateRetries = 0;
        candidateRetryPending = false;
    }

    private void handleFatal(final String message) {
        if (closed.get()) {
            return;
        }
        if (!fatalScheduled.compareAndSet(false, true)) {
            return;
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (closed.get()) {
                    return;
                }
                bridge.emit("error", message);
                listener.onSessionFatal();
            }
        });
    }

    private void handleFatalIfCurrent(int gen, String message) {
        if (gen != peerGeneration) {
            return;
        }
        handleFatal(message);
    }

    void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        signalingClosing = true;

        SignalSocket ws = signalSocket;
        signalSocket = null;
        if (ws != null) {
            try {
                ws.close();
            } catch (Throwable t) {
                Log.w(TAG, "close signaling failed", t);
            }
        }

        closePeerOnly();
        mainHandler.removeCallbacksAndMessages(null);

        try {
            if (capturer != null) {
                capturer.stopCapture();
            }
        } catch (Throwable t) {
            Log.w(TAG, "stopCapture failed", t);
        }
        try {
            if (capturer != null) {
                capturer.dispose();
            }
        } catch (Throwable t) {
            Log.w(TAG, "dispose capturer failed", t);
        }
        capturer = null;
        try {
            if (surfaceTextureHelper != null) {
                surfaceTextureHelper.dispose();
            }
        } catch (Throwable t) {
            Log.w(TAG, "dispose SurfaceTextureHelper failed", t);
        }
        surfaceTextureHelper = null;
        try {
            if (videoTrack != null) {
                videoTrack.dispose();
            }
        } catch (Throwable t) {
            Log.w(TAG, "dispose videoTrack failed", t);
        }
        videoTrack = null;
        try {
            if (videoSource != null) {
                videoSource.dispose();
            }
        } catch (Throwable t) {
            Log.w(TAG, "dispose videoSource failed", t);
        }
        videoSource = null;
        try {
            if (factory != null) {
                factory.dispose();
            }
        } catch (Throwable t) {
            Log.w(TAG, "dispose PeerConnectionFactory failed", t);
        }
        factory = null;
        try {
            if (eglBase != null) {
                eglBase.release();
            }
        } catch (Throwable t) {
            Log.w(TAG, "release EglBase failed", t);
        }
        eglBase = null;
        captureStarted = false;
        signalJoined = false;
        agentPresent = false;
    }

    private final class SessionPeerObserver implements PeerConnection.Observer {
        private final int gen;

        SessionPeerObserver(int gen) {
            this.gen = gen;
        }

        @Override
        public void onSignalingChange(PeerConnection.SignalingState state) {
        }

        @Override
        public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
            if (gen != peerGeneration || closed.get()) {
                return;
            }
            if (state == PeerConnection.IceConnectionState.FAILED) {
                handleFatalIfCurrent(gen, "ICE 连接失败");
            } else if (state == PeerConnection.IceConnectionState.CONNECTED
                    || state == PeerConnection.IceConnectionState.COMPLETED) {
                bridge.emit("state", "ice_connected");
            }
        }

        @Override
        public void onConnectionChange(PeerConnection.PeerConnectionState state) {
            if (gen != peerGeneration || closed.get()) {
                return;
            }
            if (state == PeerConnection.PeerConnectionState.CONNECTED) {
                bridge.emit("state", "webrtc_connected");
            } else if (state == PeerConnection.PeerConnectionState.FAILED) {
                handleFatalIfCurrent(gen, "WebRTC 连接失败");
            }
        }

        @Override
        public void onIceConnectionReceivingChange(boolean receiving) {
        }

        @Override
        public void onIceGatheringChange(PeerConnection.IceGatheringState state) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) {
                onIceGatheringComplete(gen);
            }
        }

        @Override
        public void onIceCandidate(IceCandidate candidate) {
            // Non-trickle: candidates are carried in the gathered local SDP.
        }

        @Override
        public void onIceCandidatesRemoved(IceCandidate[] candidates) {
        }

        @Override
        public void onAddStream(MediaStream stream) {
        }

        @Override
        public void onRemoveStream(MediaStream stream) {
        }

        @Override
        public void onDataChannel(DataChannel channel) {
        }

        @Override
        public void onRenegotiationNeeded() {
        }
    }

    private final class SessionDataChannelObserver implements DataChannel.Observer {
        private final int gen;

        SessionDataChannelObserver(int gen) {
            this.gen = gen;
        }

        @Override
        public void onBufferedAmountChange(long previousAmount) {
        }

        @Override
        public void onStateChange() {
            DataChannel dc = dataChannel;
            if (dc == null || gen != peerGeneration || closed.get()) {
                return;
            }
            if (dc.state() == DataChannel.State.OPEN) {
                bridge.emit("state", "control_open");
            } else if (dc.state() == DataChannel.State.CLOSED) {
                bridge.emit("state", "control_closed");
            }
        }

        @Override
        public void onMessage(DataChannel.Buffer buffer) {
            if (buffer == null || buffer.binary || buffer.data == null) {
                return;
            }
            if (gen != peerGeneration || closed.get()) {
                return;
            }
            String text = StandardCharsets.UTF_8.decode(buffer.data).toString();
            bridge.emit("control", text);
        }
    }

    private final class OfferSdpObserver implements SdpObserver {
        private final int gen;
        private final PeerConnection pc;

        OfferSdpObserver(int gen, PeerConnection pc) {
            this.gen = gen;
            this.pc = pc;
        }

        @Override
        public void onCreateSuccess(final SessionDescription offer) {
            synchronized (WebRtcSession.this) {
                if (closed.get() || gen != peerGeneration || peerConnection != pc) {
                    return;
                }
            }
            try {
                pc.setLocalDescription(new SdpObserver() {
                    @Override
                    public void onCreateSuccess(SessionDescription sdp) {
                    }

                    @Override
                    public void onSetSuccess() {
                        onLocalDescriptionSet(gen);
                    }

                    @Override
                    public void onCreateFailure(String error) {
                    }

                    @Override
                    public void onSetFailure(String error) {
                        handleFatalIfCurrent(gen, "setLocalDescription 失败: " + error);
                    }
                }, offer);
            } catch (Throwable t) {
                handleFatalIfCurrent(gen, "setLocalDescription 异常: " + t.getMessage());
            }
        }

        @Override
        public void onSetSuccess() {
        }

        @Override
        public void onCreateFailure(String error) {
            handleFatalIfCurrent(gen, "createOffer 失败: " + error);
        }

        @Override
        public void onSetFailure(String error) {
        }
    }

    private final class RemoteAnswerSdpObserver implements SdpObserver {
        private final int gen;

        RemoteAnswerSdpObserver(int gen) {
            this.gen = gen;
        }

        @Override
        public void onCreateSuccess(SessionDescription sdp) {
        }

        @Override
        public void onSetSuccess() {
            if (gen != peerGeneration || closed.get()) {
                return;
            }
            bridge.emit("state", "answer_applied");
        }

        @Override
        public void onCreateFailure(String error) {
        }

        @Override
        public void onSetFailure(String error) {
            handleFatalIfCurrent(gen, "setRemoteDescription 失败: " + error);
        }
    }

    private final class SignalSocket extends WebSocketClient {
        SignalSocket(URI serverUri) {
            super(serverUri);
        }

        @Override
        public void onOpen(ServerHandshake handshake) {
            if (closed.get()) {
                return;
            }
            try {
                JSONObject join = new JSONObject();
                join.put("type", "join");
                join.put("room", room);
                join.put("role", ROLE_DEVICE);
                send(join.toString());
                bridge.emit("state", "signaling_open");
            } catch (Throwable t) {
                handleFatal("发送 join 失败: " + t.getMessage());
            }
        }

        @Override
        public void onMessage(String message) {
            if (closed.get()) {
                return;
            }
            onSignalMessage(message);
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
            if (closed.get() || signalingClosing) {
                return;
            }
            handleFatal("信令连接已断开" + (reason == null || reason.isEmpty() ? "" : ": " + reason));
        }

        @Override
        public void onError(Exception ex) {
            if (closed.get() || signalingClosing) {
                return;
            }
            handleFatal("信令 WebSocket 错误: " + (ex == null ? "unknown" : ex.getMessage()));
        }
    }
}
