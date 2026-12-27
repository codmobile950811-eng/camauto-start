package com.thadinana.cam;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.NV21Buffer;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpParameters;
import org.webrtc.RtpSender;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Sends the analysed NV21 frames to browsers over WebRTC. No STUN/TURN: host candidates are enough
 * on Tailscale or the same Wi-Fi. Signalling is one HTTP POST (offer in, complete answer out).
 */
final class WebRtcStreamer {
    private static final int MAX_PEERS = 2;
    private static final int MAX_BITRATE = 10000000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<PeerConnection> peers = new ArrayList<>();
    private EglBase egl;
    private PeerConnectionFactory factory;
    private VideoSource source;
    private VideoTrack track;
    private boolean closed = false;

    private void init(Context c) {
        if (factory != null) return;
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                .builder(c.getApplicationContext()).createInitializationOptions());
        egl = EglBase.create();
        PeerConnectionFactory.Options o = new PeerConnectionFactory.Options();
        o.disableNetworkMonitor = true;                // plain interface scan, which includes Tailscale's tun0
        factory = PeerConnectionFactory.builder()
                .setOptions(o)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, false))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();
        source = factory.createVideoSource(false);
        source.getCapturerObserver().onCapturerStarted(true);
        track = factory.createVideoTrack("video", source);
    }

    synchronized int viewers() {
        return peers.size();
    }

    /** ANALYSIS THREAD. */
    synchronized void push(byte[] nv21, int w, int h) {
        if (closed || peers.isEmpty()) return;
        VideoFrame f = new VideoFrame(new NV21Buffer(nv21.clone(), w, h, null), 0, System.nanoTime());
        source.getCapturerObserver().onFrameCaptured(f);
        f.release();
    }

    /** HTTP THREAD. Returns the answer SDP with all local candidates in it. */
    String answer(Context c, String offer) throws Exception {
        final CountDownLatch gathered = new CountDownLatch(1);
        final PeerConnection[] self = new PeerConnection[1];
        PeerConnection pc;
        synchronized (this) {
            if (closed) throw new IllegalStateException("stopping");
            init(c);
            while (peers.size() >= MAX_PEERS) peers.remove(0).dispose();
            PeerConnection.RTCConfiguration cfg = new PeerConnection.RTCConfiguration(new ArrayList<>());
            cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            pc = factory.createPeerConnection(cfg, new PeerConnection.Observer() {
                @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
                    if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.countDown();
                }
                @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
                    // never dispose from inside a WebRTC callback
                    if (s == PeerConnection.IceConnectionState.FAILED) main.post(() -> drop(self[0]));
                    else if (s == PeerConnection.IceConnectionState.DISCONNECTED)
                        main.postDelayed(() -> dropIfStillDown(self[0]), 10000);
                }
                @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
                @Override public void onIceConnectionReceivingChange(boolean b) {}
                @Override public void onIceCandidate(IceCandidate i) {}
                @Override public void onIceCandidatesRemoved(IceCandidate[] i) {}
                @Override public void onAddStream(MediaStream m) {}
                @Override public void onRemoveStream(MediaStream m) {}
                @Override public void onDataChannel(DataChannel d) {}
                @Override public void onRenegotiationNeeded() {}
            });
            if (pc == null) throw new IllegalStateException("no peer connection");
            self[0] = pc;
            peers.add(pc);
        }
        try {
            Step set = new Step();
            pc.setRemoteDescription(set, new SessionDescription(SessionDescription.Type.OFFER, offer));
            set.await();
            RtpSender sender = pc.addTrack(track, Collections.singletonList("cam"));
            Step create = new Step();
            pc.createAnswer(create, new MediaConstraints());
            create.await();
            Step local = new Step();
            pc.setLocalDescription(local, create.sdp);
            local.await();
            tune(sender);
            gathered.await(2, TimeUnit.SECONDS);
            return pc.getLocalDescription().description;
        } catch (Exception e) {
            drop(pc);
            throw e;
        }
    }

    /** Cap the bitrate; on a weak link keep the chosen resolution and drop frame rate instead. */
    private static void tune(RtpSender sender) {
        RtpParameters p = sender.getParameters();
        for (RtpParameters.Encoding e : p.encodings) e.maxBitrateBps = MAX_BITRATE;
        p.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION;
        sender.setParameters(p);
    }

    private synchronized void drop(PeerConnection pc) {
        if (pc != null && peers.remove(pc)) pc.dispose();
    }

    private synchronized void dropIfStillDown(PeerConnection pc) {
        if (pc == null || !peers.contains(pc)) return;
        PeerConnection.IceConnectionState s = pc.iceConnectionState();
        if (s == PeerConnection.IceConnectionState.DISCONNECTED || s == PeerConnection.IceConnectionState.FAILED) drop(pc);
    }

    synchronized void close() {
        closed = true;
        for (PeerConnection pc : peers) pc.dispose();
        peers.clear();
        if (track != null) track.dispose();
        if (source != null) source.dispose();
        if (factory != null) factory.dispose();
        if (egl != null) egl.release();
        track = null; source = null; factory = null; egl = null;
    }

    /** Turns one asynchronous SDP operation into a blocking call. */
    private static final class Step implements SdpObserver {
        private final CountDownLatch done = new CountDownLatch(1);
        SessionDescription sdp;
        private String error;
        @Override public void onCreateSuccess(SessionDescription s) { sdp = s; done.countDown(); }
        @Override public void onSetSuccess() { done.countDown(); }
        @Override public void onCreateFailure(String e) { error = e; done.countDown(); }
        @Override public void onSetFailure(String e) { error = e; done.countDown(); }
        void await() throws Exception {
            if (!done.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("SDP timeout");
            if (error != null) throw new IllegalStateException(error);
        }
    }
}
