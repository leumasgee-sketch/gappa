package nie.translator.rtranslator.chat;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.Camera2Enumerator;
import org.webrtc.CameraVideoCapturer;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RTCStats;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.chats.ChatTranslate;
import nie.translator.rtranslator.cloud.ClaudeTranslator;
import nie.translator.rtranslator.family.Me;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.voice_translation.neural_networks.NeuralNetworkApi;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.Recognizer;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.RecognizerListener;

/**
 * mr115: one Gappa video (or voice) call with live captions, 1:1 only.
 *
 * Media goes phone to phone with WebRTC (through Cloudflare's TURN only when the networks block a direct path).
 * The relay rings the other phone (push) and passes the few set-up messages (offer, answer, network candidates)
 * over a WebSocket for this call only. Each phone captions its OWN speaker: the call's microphone audio is cut into
 * phrases at pauses (CallCutter), written down by Gappa's speech model in the language this person speaks, translated
 * (Claude Haiku, short prompt; the phone's own translator if Claude is slow or off) and sent over a data channel.
 * No call audio, video or caption text is saved anywhere; logs get counts and timings only.
 *
 * All state lives on the main thread; WebRTC and network callbacks post to it.
 */
public final class CallSession {
    public enum State {RINGING_OUT, RINGING_IN, CONNECTING, LIVE, ENDED}

    /** One caption line: what was said, and its translation when it arrives. */
    public static final class Line {
        public final String id;
        public final boolean mine, marathi;
        public String said = "";
        public volatile String translated = "";   // build 8: set on the main thread, checked by caption workers
        public boolean translatedByClaude;
        /** mine: their phone says they've had time to read it (build 3: the read tick). */
        public boolean read;
        /** mine: their phone says the words arrived (owner 12-26). */
        public boolean got;
        /** mine: they read the language it was said in, so it was sent as is (review 12-19: status stuck on "translating"). */
        public boolean asSaid;
        long saidAt;   // when the words were written down here (mine) or arrived here (theirs)

        Line(String id, boolean mine, boolean marathi) {
            this.id = id;
            this.mine = mine;
            this.marathi = marathi;
        }
    }

    static final long RING_MS = 45_000;
    static final int CLAUDE_WAIT_MS = 4000;
    /** Careful mode (owner 12-19): the person's own model (Opus/Sonnet) for hard subjects; captions may take this long. */
    static final int CAREFUL_WAIT_MS = 15000, CAREFUL_LISTENER_AFTER_MS = 17000;
    // owner 12-19: the phone with the better connection should do the work. Words are written down on the speaker's
    // phone and sent at once (two ways: inside the call and through the relay). If no translation has arrived
    // LISTENER_AFTER_MS after the words, the listener's phone translates them itself; the speaker's phone holds back
    // its own offline fallback until OFFLINE_AFTER_MS so the listener's Claude can win. The first translation shown stays.
    static final int LISTENER_AFTER_MS = 2500, OFFLINE_AFTER_MS = 5000;   // a caption later than this is late anyway: the phone's own translation shows

    private static CallSession current;
    private static final Handler main = new Handler(Looper.getMainLooper());

    public final String chat, call, peerId, peerName;
    public final boolean outgoing;
    public final Context app;
    private boolean video;
    private volatile State state;   // read by the caption workers
    private String endReason = "";
    private long liveSince;

    // captions (main thread)
    private final List<Line> lines = new ArrayList<>();
    private boolean theyTalk, meMarathi, captionsOff;
    private long theirLastLineAt;
    private String captionsNote = "";
    /** mr134: this phone (or theirs) has too little memory to write down what its person says during a call. */
    private boolean tooSmall, theyTooSmall;
    /** Their Gappa confirms each line as it arrives (mr138 and newer). */
    private boolean theyConfirm;
    private final CallSent sent = new CallSent();
    private int pressLine;

    // controls
    private boolean muted, cameraOff, speaker = true, holdMode, holding, frontCamera = true;
    private boolean started, remoteVideo, theirCameraOff, theirSignalWeak;

    private Runnable listener;
    // Gappa Test: the test phone "test partner" (plays a scripted Marathi chat into the call; see TestPartner)
    private TestPartner partner;
    /** Careful mode, on for both phones once either turns it on ({k:"careful"}). */
    private boolean careful, carefulByThem;
    private boolean partnerTalk;
    private boolean theyReadMarathi, knowTheirLanguage, helloSent;

    // build 8 (A1, owner 12-19): "Translate offline only" is per person. A phone with it on never contacts Claude, and
    // the other phone sends this person's words to Claude only after they accept a "translate both sides" offer.
    /** From their hello: their owner allows Claude for their own words. Unknown counts as no. */
    private volatile boolean theirCloud;   // read by the caption workers (ChatGPT build-12 review A6)
    private boolean theirCloudKnown;   // build 11: known = their app says (build 8+)
    /** iShare: they accepted my offer (this phone translates their words with my Claude). theyShare: I accepted theirs. */
    private volatile boolean iShare, theyShare;   // theyShare is read by the caption worker
    /** An offer from them waiting for this person's answer; my own offer waiting for theirs. */
    private boolean offerFromThem, myOfferPending;

    private void sayHello() {
        helloSent = true;
        sendData(new JSONObjectBuilder().put("k", "hello").put("readsMr", MyLanguage.isMarathi(app)).put("cloud", myCloud()).put("small", tooSmall).put("got", true).json);
    }

    /** This person allows Claude (a code or key, and "Translate offline only" off). */
    public boolean myCloud() {
        return nie.translator.rtranslator.cloud.ClaudeTranslator.callCloudAllowed(app);
    }

    /** Their words may go to Claude from this phone: I allow Claude, and they do too or accepted my offer. */
    private boolean theirWordsToClaude() {
        return CallPolicy.theirWordsToClaude(myCloud(), theirCloud, iShare);
    }


    /** Show "Translate both sides with my Claude": I have Claude, they don't, nothing offered or agreed yet. */
    public boolean canOfferShare() {
        return state == State.LIVE && knowTheirLanguage && theirCloudKnown && myCloud() && !theirCloud && !iShare && !myOfferPending;
    }

    public boolean sharing() {
        return iShare;
    }

    public boolean sharedByThem() {
        return theyShare;
    }

    public boolean theyUseOfflineOnly() {
        return knowTheirLanguage && theirCloudKnown && !theirCloud;
    }

    /**
     * Build 11 (a tester was shown "offline translation" though they use Claude: their app was older and
     * didn't say): their app doesn't report its translation setting, so it needs updating.
     */
    public boolean theirAppOld() {
        return knowTheirLanguage && !theirCloudKnown;
    }

    /** An offer from them is waiting: the screen asks once. */
    public boolean shareOffered() {
        return offerFromThem;
    }

    void offerShare() {
        if (!canOfferShare()) return;
        myOfferPending = true;
        sendData(new JSONObjectBuilder().put("k", "share").put("a", "offer").json);
        new Diagnostics.Row("call").note("offered to translate both sides").log();
        changed();
    }

    void answerShare(boolean yes) {
        if (!offerFromThem) return;
        offerFromThem = false;
        theyShare = yes;
        sendData(new JSONObjectBuilder().put("k", "share").put("a", yes ? "accept" : "decline").json);
        new Diagnostics.Row("call").note("their offer to translate both sides: " + (yes ? "accepted" : "declined")).log();
        changed();
    }

    /** Either person stops sharing: back to each phone's own setting. */
    void stopShare() {
        if (!iShare && !theyShare) return;
        iShare = theyShare = false;
        myOfferPending = false;
        sendData(new JSONObjectBuilder().put("k", "share").put("a", "stop").json);
        new Diagnostics.Row("call").note("stopped translating both sides").log();
        changed();
    }

    /** They read the language I'm speaking: my words need no translation (owner 12-19: both English, every line went to Marathi). */
    private boolean sameLanguage(boolean spokenMarathi) {
        return knowTheirLanguage && theyReadMarathi == spokenMarathi;
    }

    // build 3 (owner 12-19): flow cues and call timings
    private long beginAt, overlapFrom, overlapAt, reactionAt;
    private String reaction = "", reactionFromMe = "", route = "";
    private int overlaps, reactionsSent, reactionsGot, reconnects;
    // their voice, muted while this person talks on the loudspeaker (mr122)
    private AudioTrack remoteAudio;

    // WebRTC
    private EglBase egl;
    private PeerConnectionFactory factory;
    private PeerConnection pc;
    private JavaAudioDeviceModule adm;
    private AudioSource audioSource;
    private AudioTrack audioTrack;
    private VideoSource videoSource;
    private VideoTrack videoTrack;
    private CameraVideoCapturer capturer;
    private SurfaceTextureHelper textures;
    private DataChannel channel;
    private final ProxySink localSink = new ProxySink(), remoteSink = new ProxySink();
    private final List<IceCandidate> earlyCandidates = new ArrayList<>();
    // build 9 (calls never connected across the internet, 12-20): what each phone offered and got, by kind only
    // (type/protocol/address family; never an address)
    private final java.util.TreeMap<String, Integer> localKinds = new java.util.TreeMap<>(), remoteKinds = new java.util.TreeMap<>();
    private long iceT0;

    private static void count(java.util.Map<String, Integer> m, String k) {
        Integer n = m.get(k);
        m.put(k, n == null ? 1 : n + 1);
    }
    private boolean remoteSet, offered;

    private CallSignal signal;
    private boolean micAllowed = true;
    private final ExecutorService work = Executors.newSingleThreadExecutor();   // ring, network set-up (small, few jobs)
    // build 8 (review A3): caption work is bounded. One phrase at a time for this phone's own words, at most 4 waiting
    // (the oldest is dropped: a late caption is worth less than a new one); the listener side and "what did they mean"
    // get at most 2 requests at once and 4 waiting. All of it is thrown away at hang-up.
    private final java.util.concurrent.ThreadPoolExecutor captions = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(4), new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
    private final java.util.concurrent.ThreadPoolExecutor claude = new java.util.concurrent.ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(4), new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
    /** A phrase that waited this long for its turn skips Claude (its caption would come far too late anyway). */
    static final int STALE_MS = 12000;
    /** Build 8 (review A2/B4): bumped on mute, hold release-cancel, language switch and end; older speech is dropped. */
    private volatile int speechEpoch;

    /** Review 12-19: after the call ends the executors are shut down; late work is dropped instead of crashing. */
    private void exec(Runnable r) {
        try {
            work.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException ended) {
            // the call is over
        }
    }
    private CallCutter cutter;
    private final ArrayDeque<float[]> phrases = new ArrayDeque<>();
    private Recognizer recognizer;
    private RecognizerListener recListener;
    private volatile boolean recWaiting;
    private int lineNo;
    private AudioManager audio;
    private int oldAudioMode = AudioManager.MODE_NORMAL;
    private boolean oldSpeaker;

    private CallSession(Context c, String chat, String call, String peerId, String peerName, boolean outgoing, boolean video) {
        this.app = c.getApplicationContext();
        this.chat = chat;
        this.call = call;
        this.peerId = peerId;
        this.peerName = peerName == null || peerName.trim().isEmpty() ? "" : peerName.trim();
        this.outgoing = outgoing;
        this.video = video;
        this.state = outgoing ? State.RINGING_OUT : State.RINGING_IN;
        ringingSince = SystemClock.elapsedRealtime();
        // 12-20 (mr117, test phone): a phone whose "caller gave up" never arrived (no push) kept its Answer screen up for
        // 7 minutes and answered the next call "busy". An incoming ring now ends itself a little after the caller's.
        if (!outgoing) main.postDelayed(ringInTimeout, RING_MS + 15_000);
        String v = androidx.preference.PreferenceManager.getDefaultSharedPreferences(app).getString("chatSpeak:" + chat, "");
        meMarathi = v.isEmpty() ? MyLanguage.isMarathi(app) : "mr".equals(v);
    }

    // ------------------------------------------------------------------------------------------- starting

    /** A call is ringing, connecting or live on this phone. */
    public static boolean onCall() {
        CallSession c = current;
        return c != null && c.state != State.ENDED;
    }

    public static CallSession current() {
        return current;
    }

    /** Calling out from a chat. null when a call is already on. */
    static CallSession dial(Context c, String chat, String peerId, String peerName, boolean video) {
        if (!nie.translator.rtranslator.BuildConfig.CALLS) return null;   // review A8: enforced here, not only by hiding buttons
        if (current != null && current.state != State.ENDED) return null;
        current = new CallSession(c, chat, CallSignal.newCallId(), peerId, peerName, true, video);
        return current;
    }

    /** An incoming call that was answered (or is showing its Answer screen). */
    static CallSession incoming(Context c, String chat, String call, String peerId, String peerName, boolean video) {
        if (!nie.translator.rtranslator.BuildConfig.CALLS) return null;
        if (current != null && current.state != State.ENDED) return current.call.equals(call) ? current : null;
        current = new CallSession(c, chat, call, peerId, peerName, false, video);
        return current;
    }

    /** The screen is ready and permissions are settled: ring out, or join after Answer. */
    void begin(boolean camera, boolean mic) {
        if (started) return;   // a re-opened screen must not set the call up twice
        started = true;
        beginAt = SystemClock.elapsedRealtime();
        iceT0 = beginAt;
        if (!camera) video = false;
        CallMemory.enter(app, meMarathi);   // mr120: small phones free the offline translator for the call
        if (state == State.RINGING_IN) {
            state = State.CONNECTING;
            main.postDelayed(connectTimeout, CONNECT_MS);
        }
        if (mic || video) startService();   // review B5: a video-only call (mic refused) keeps going too; CallService picks the types granted
        new Diagnostics.Row("call").note((outgoing ? "dial" : "answer") + (video ? " video" : " voice") + (mic ? "" : " no mic")).log();
        exec(() -> {
            List<PeerConnection.IceServer> ice = iceServers();
            main.post(() -> {
                if (state == State.ENDED) return;
                try {
                    setUpMedia(ice, mic);
                } catch (Throwable e) {
                    new Diagnostics.Row("call").note("media failed: " + e.getClass().getSimpleName()).log();
                    end("Couldn't start the call on this phone.", "या फोनवर कॉल सुरू झाला नाही.", true);
                    return;
                }
                openSignal();
                if (outgoing) {
                    exec(() -> ring("ring"));
                    main.postDelayed(ringTimeout, RING_MS);
                }
            });
        });
    }

    /** Build 8 (review A4): once answered, a call that isn't connected within this long ends instead of spinning forever. */
    static final long CONNECT_MS = 30_000;
    private final Runnable connectTimeout = () -> {
        if (state == State.CONNECTING) {
            if (signal != null) signal.send(new JSONObjectBuilder().put("t", "hangup").json);
            end("Couldn't connect the call. Check the internet and try again.", "कॉल जोडला गेला नाही. इंटरनेट तपासा आणि पुन्हा प्रयत्न करा.", true);
        }
    };

    /** An offer/answer step failed (WebRTC): before the call is live that means no call. */
    private void sdpFailed(String what) {
        main.post(() -> {
            if (state == State.ENDED || state == State.LIVE) return;
            new Diagnostics.Row("call").note("set-up failed at " + what).log();
            if (signal != null) signal.send(new JSONObjectBuilder().put("t", "hangup").json);
            end("Couldn't connect the call.", "कॉल जोडला गेला नाही.", true);
        });
    }

    /** Build 8 (call log in the chat): how a call that never went live ended: noanswer, declined, missed; else failed. */
    private String outcome = "";

    private long ringingSince;

    /** An incoming ring that nobody answered and nobody cancelled (the caller's cancel got lost). */
    private final Runnable ringInTimeout = this::ringInTimedOut;

    private void ringInTimedOut() {
        if (state == State.RINGING_IN) {
            new Diagnostics.Row("call").note("incoming ring timed out (no cancel arrived)").log();
            CallRing.cancel(app, call);
            theyGaveUp();
        }
    }

    /** True for an incoming ring older than the caller's own ring time: the caller has certainly given up. */
    boolean staleRing() {
        return state == State.RINGING_IN && SystemClock.elapsedRealtime() - ringingSince > RING_MS + 5_000;
    }

    private final Runnable ringTimeout = () -> {
        if (state == State.RINGING_OUT) {
            outcome = "noanswer";
            exec(() -> ring("cancel"));
            end("No answer.", "उत्तर नाही.", true);
        }
    };

    private void ring(String act) {
        try {
            ChatApi.Reply r = ChatApi.post(app, "/v1/chat/call", new JSONObject().put("chat", chat).put("call", call).put("video", video).put("act", act));
            new Diagnostics.Row("call").note(act + (r.ok() ? " sent " + r.json.optInt("sent") + " live " + r.json.optInt("live") : " failed " + r.error())).log();
            if ("ring".equals(act) && r.ok() && r.json.optInt("sent") == 0 && r.json.optInt("live") == 0)
                main.post(() -> {
                    if (state == State.RINGING_OUT) captionsNote = pick("Their phone may not ring: it hasn't set up chat alerts.", "त्यांचा फोन वाजणार नाही कदाचित.");
                    changed();
                });
        } catch (Throwable e) {
            new Diagnostics.Row("call").note(act + " failed: " + e.getClass().getSimpleName()).log();
        }
    }

    private List<PeerConnection.IceServer> iceServers() {
        List<PeerConnection.IceServer> out = new ArrayList<>();
        try {
            // review A7: TURN is only for an open call of this chat (the caller's first request opens it)
            ChatApi.Reply r = ChatApi.get(app, "/v1/chat/turn?chat=" + ChatApi.enc(chat) + "&call=" + ChatApi.enc(call));
            if (r.status == 409 || r.status == 429 || r.status == 410 || r.status == 403) {
                final int st = r.status;
                new Diagnostics.Row("call").note("call refused by the relay: HTTP " + st).log();
                main.post(() -> {
                    if (st == 409) {
                        outcome = "declined";
                        end("One of you is already on a call.", "तुमच्यापैकी कोणी आधीच कॉलवर आहे.", true);
                    } else if (st == 429) end("Too many calls just now. Try again in a few minutes.", "आत्ता खूप कॉल झाले. काही मिनिटांनी पुन्हा प्रयत्न करा.", true);
                    else end("That call has ended.", "तो कॉल संपला.", true);
                });
                return out;
            }
            JSONArray a = r.ok() ? r.json.optJSONArray("iceServers") : null;
            if (a != null) for (int i = 0; i < a.length(); i++) {
                JSONObject s = a.optJSONObject(i);
                if (s == null) continue;
                List<String> urls = new ArrayList<>();
                Object u = s.opt("urls");
                if (u instanceof JSONArray) for (int k = 0; k < ((JSONArray) u).length(); k++) urls.add(((JSONArray) u).optString(k));
                else if (u instanceof String) urls.add((String) u);
                if (urls.isEmpty()) continue;
                PeerConnection.IceServer.Builder b = PeerConnection.IceServer.builder(urls);
                if (s.has("username")) b.setUsername(s.optString("username"));
                if (s.has("credential")) b.setPassword(s.optString("credential"));
                out.add(b.createIceServer());
            }
            new Diagnostics.Row("call").note("ice servers " + out.size() + (r.json.optBoolean("turn") ? " with relay" : "")).log();
        } catch (Throwable e) {
            new Diagnostics.Row("call").note("ice servers failed: " + e.getClass().getSimpleName()).log();
        }
        if (out.isEmpty())
            out.add(PeerConnection.IceServer.builder(java.util.Arrays.asList("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302")).createIceServer());
        return out;
    }

    private static boolean initialised;

    private void setUpMedia(List<PeerConnection.IceServer> ice, boolean mic) {
        if (!initialised) {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app).createInitializationOptions());
            initialised = true;
        }
        egl = EglBase.create();
        cutter = new CallCutter(this::phrase);
        cutter.setExtraPause(waitLonger() ? CallCutter.LONGER_MS : 0);
        if (TestPartner.on(app)) {
            partner = new TestPartner(app, new TestPartner.Voice() {
                public void said(String text, boolean mr) {
                    if (state == State.LIVE) heard(text, mr);
                }

                public void talking(boolean on) {
                    partnerTalk = on;
                }
            });
            new Diagnostics.Row("call").note("test partner on").log();
        }
        final TestPartner tp = partner;
        JavaAudioDeviceModule.Builder ab = JavaAudioDeviceModule.builder(app)
                .setUseHardwareAcousticEchoCanceler(tp == null)
                .setUseHardwareNoiseSuppressor(tp == null)
                .setAudioRecordErrorCallback(new JavaAudioDeviceModule.AudioRecordErrorCallback() {
                    public void onWebRtcAudioRecordInitError(String m) {
                        new Diagnostics.Row("call").note("mic init error: " + m).log();
                    }

                    public void onWebRtcAudioRecordStartError(JavaAudioDeviceModule.AudioRecordStartErrorCode c, String m) {
                        new Diagnostics.Row("call").note("mic start error: " + c + " " + m).log();
                    }

                    public void onWebRtcAudioRecordError(String m) {
                        new Diagnostics.Row("call").note("mic error: " + m).log();
                    }
                })
                .setSamplesReadyCallback(s -> micSound(s.getData(), s.getChannelCount(), s.getSampleRate()))
                .setPlaybackSamplesReadyCallback(s -> {
                    float loud = CallCutter.rms16(s.getData());
                    TestMic.played(loud);   // Gappa Test only
                    if (cutter != null) cutter.playback(loud);
                });
        if (tp != null) ab.setAudioBufferCallback((buf, format, channels, rate, bytes, ts) -> {
            tp.fill(buf, channels, rate, bytes);
            return ts;
        });
        else if (TestMic.on()) ab.setAudioBufferCallback((buf, format, channels, rate, bytes, ts) -> {   // Gappa Test only
            TestMic.fill(buf, channels, rate, bytes);
            return ts;
        });
        TestMic.deadMic(this::micSound);   // Gappa Test only
        adm = ab.createAudioDeviceModule();
        factory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(adm)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();
        PeerConnection.RTCConfiguration cfg = new PeerConnection.RTCConfiguration(ice);
        cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        cfg.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
        pc = factory.createPeerConnection(cfg, observer);
        if (pc == null) throw new IllegalStateException("no peer connection");

        audioSource = factory.createAudioSource(new MediaConstraints());
        audioTrack = factory.createAudioTrack("gappa-a", audioSource);
        micAllowed = mic;   // review B5: without the mic permission the track stays off, whatever is tapped
        audioTrack.setEnabled(mic && !holdMode);
        if (!mic) muted = true;
        pc.addTrack(audioTrack, Collections.singletonList("gappa"));
        if (video) startCamera();
        else {
            // still receive their video if they turn theirs on later? v1: voice calls stay voice both ways
        }
        DataChannel.Init init = new DataChannel.Init();
        init.negotiated = true;   // both phones open the same channel: nothing to announce
        init.id = 1;
        init.ordered = true;
        channel = pc.createDataChannel("captions", init);
        channel.registerObserver(new DataChannel.Observer() {
            public void onBufferedAmountChange(long l) {
            }

            public void onStateChange() {
                main.post(() -> {
                    if (channel != null && channel.state() == DataChannel.State.OPEN) {
                        if (cameraOff()) sendData(new JSONObjectBuilder().put("k", "cam").put("off", true).json);
                        sayHello();
                    }
                });
            }

            public void onMessage(DataChannel.Buffer b) {
                ByteBuffer d = b.data;
                byte[] bytes = new byte[d.remaining()];
                d.get(bytes);
                String s = new String(bytes, StandardCharsets.UTF_8);
                main.post(() -> onData(s));
            }
        });

        audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (audio != null) {
            oldAudioMode = audio.getMode();
            oldSpeaker = audio.isSpeakerphoneOn();
            audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
            speaker = video && !headset();   // a video call is held away from the ear; a headset always wins
            setSpeaker(speaker);
            audio.registerAudioDeviceCallback(deviceWatch, main);
        }
        // Gappa Test 12-19: this asked captionsWanted(), which is false until the call is LIVE, so the model never
        // loaded and no call ever got a caption. Load it while the call connects.
        if (partner == null && CallMemory.tiny(app)) captionsOff = tooSmall = true;   // mr134
        if (!captionsOff && partner == null) loadSpeechModel();
    }

    private void startCamera() {
        Camera2Enumerator en = new Camera2Enumerator(app);
        String name = null;
        for (String d : en.getDeviceNames()) if (en.isFrontFacing(d)) name = d;
        if (name == null && en.getDeviceNames().length > 0) name = en.getDeviceNames()[0];
        if (name == null) {
            video = false;
            return;
        }
        frontCamera = en.isFrontFacing(name);
        capturer = en.createCapturer(name, null);
        textures = SurfaceTextureHelper.create("gappa-camera", egl.getEglBaseContext());
        videoSource = factory.createVideoSource(false);
        capturer.initialize(textures, app, videoSource.getCapturerObserver());
        capturer.startCapture(640, 480, 24);   // modest: kinder to budget phones and slow networks
        videoTrack = factory.createVideoTrack("gappa-v", videoSource);
        videoTrack.addSink(localSink);
        videoSender = pc.addTrack(videoTrack, Collections.singletonList("gappa"));
    }

    // ------------------------------------------------------------------------------------------- signalling

    private void openSignal() {
        final CallSignal[] mine = new CallSignal[1];
        mine[0] = new CallSignal(app, chat, call, new CallSignal.Listener() {
            public void message(JSONObject o) {
                main.post(() -> {
                    if (signal != mine[0]) return;   // ChatGPT build-12 review A2: an old, replaced line says nothing
                    signalRetries = 0;   // it works again
                    onSignal(o);
                });
            }

            public void closed(boolean failed) {
                main.post(() -> {
                    if (signal == mine[0]) onSignalClosed(failed);   // an old, replaced socket says nothing
                });
            }
        });
        signal = mine[0];
        signal.open();
    }

    /**
     * Build 10 (test phone 12-19: a Wi-Fi blip killed the relay line, so the owner's hang-up never arrived and later
     * set-up messages would have had nowhere to go): once a call is under way, a broken relay line is opened again,
     * 1, 2, 4, 8 s apart, for as long as the call lasts. The relay lets the same phone re-join the same call.
     */
    private int signalRetries;
    private final Runnable reopenSignal = () -> {
        if (state == State.ENDED) return;
        new Diagnostics.Row("call").note("signal reconnecting (" + signalRetries + ")").log();
        openSignal();
    };

    private boolean underWay() {
        return state == State.LIVE || state == State.CONNECTING && remoteSet;
    }

    private void onSignal(JSONObject o) {
        if (state == State.ENDED) return;
        String t = o.optString("t");
        switch (t) {
            case "joined":
                if (outgoing || underWay()) {   // build 10: a re-joined relay line after a blip
                    if (reconnecting) {   // mr131: the way to agree on a new path is back: don't wait for the next round
                        main.removeCallbacks(iceRestart);
                        main.post(iceRestart);
                    }
                    break;
                }
                if (o.optInt("peers") == 0) {   // they gave up before the answer reached them
                    end("They hung up.", "त्यांनी कॉल बंद केला.", true);
                    return;
                }
                signal.send(new JSONObjectBuilder().put("t", "accept").put("video", video).json);
                break;
            case "accept":
                if (outgoing && !offered) {
                    offered = true;
                    main.removeCallbacks(ringTimeout);
                    state = State.CONNECTING;
                    main.postDelayed(connectTimeout, CONNECT_MS);
                    changed();
                    makeOffer();
                }
                break;
            case "offer":
                if (!outgoing) answer(o.optString("sdp"));
                break;
            case "answer":
                if (outgoing)
                    pc.setRemoteDescription(new Sdp("remote answer") {
                        @Override
                        public void onSetSuccess() {
                            main.post(() -> {
                                if (state != State.ENDED && pc != null) remoteReady();
                            });
                        }
                    }, new SessionDescription(SessionDescription.Type.ANSWER, o.optString("sdp")));
                break;
            case "ice": {
                JSONObject c = o.optJSONObject("c");
                if (c == null) break;
                IceCandidate ic = new IceCandidate(c.optString("mid"), c.optInt("idx"), c.optString("sdp"));
                count(remoteKinds, CallPolicy.candKind(ic.sdp));
                if (remoteSet) added(pc.addIceCandidate(ic));
                else earlyCandidates.add(ic);
                break;
            }
            case "decline":
                outcome = "declined";
                end("They can't talk right now.", "ते आत्ता बोलू शकत नाहीत.", true);
                break;
            case "busy":
                outcome = "declined";
                end("They're on another call.", "ते दुसऱ्या कॉलवर आहेत.", true);
                break;
            case "hangup":
                end("Call ended.", "कॉल संपला.", false);
                break;
            case "cap": {   // a caption that came through the relay (the data channel may have lost or delayed it)
                JSONObject d = o.optJSONObject("d");
                if (d != null) onData(d.toString());
                break;
            }
            case "left":   // build 8 (review A4): before the call is live, the other phone leaving means no call
                if (state == State.CONNECTING) end("They hung up.", "त्यांनी कॉल बंद केला.", true);
                break;
            default:
                break;   // "peer" (and "left" once live): the media decides whether the call is still on
        }
    }

    private void onSignalClosed(boolean failed) {
        // once live the call no longer needs the relay; before that, a lost socket means no call
        if (state == State.RINGING_OUT || state == State.CONNECTING && !remoteSet) {
            if (failed) end("Couldn't reach Gappa's server.", "गप्पा सर्व्हरशी संपर्क झाला नाही.", true);
        } else if (!failed && state == State.LIVE) {
            // mr131: the relay says this call is over (their phone ended it): no new path can be agreed on any more
            lineRefused = true;
            if (reconnecting) {
                main.removeCallbacks(lostTimeout);
                main.postDelayed(lostTimeout, CallNet.LOST_REFUSED_MS);
            }
        } else if (failed && underWay()) {
            main.removeCallbacks(reopenSignal);
            main.postDelayed(reopenSignal, Math.min(8000L, 1000L << Math.min(signalRetries, 3)));
            signalRetries++;
        }
    }

    private void makeOffer() {
        makeOffer(false);
    }

    private void makeOffer(boolean iceRestart) {
        MediaConstraints mc = new MediaConstraints();
        if (iceRestart) mc.mandatory.add(new MediaConstraints.KeyValuePair("IceRestart", "true"));
        mc.mandatory.add(new MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"));
        mc.mandatory.add(new MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"));
        final PeerConnection p = pc;
        if (p == null || state == State.ENDED) return;
        p.createOffer(new Sdp("offer") {
            @Override
            public void onCreateSuccess(SessionDescription d) {
                if (state == State.ENDED) return;
                p.setLocalDescription(new Sdp("local offer") {
                    @Override
                    public void onSetSuccess() {
                        main.post(() -> {
                            if (signal != null) signal.send(new JSONObjectBuilder().put("t", "offer").put("sdp", d.description).json);
                        });
                    }
                }, d);
            }
        }, mc);
    }

    private void answer(String sdp) {
        pc.setRemoteDescription(new Sdp("remote offer") {
            @Override
            public void onSetSuccess() {
                main.post(() -> {
                    final PeerConnection p = pc;
                    if (state == State.ENDED || p == null) return;   // review 12-19: hung up while connecting
                    remoteReady();
                    p.createAnswer(new Sdp("answer") {
                        @Override
                        public void onCreateSuccess(SessionDescription d) {
                            if (state == State.ENDED) return;
                            p.setLocalDescription(new Sdp("local answer") {
                                @Override
                                public void onSetSuccess() {
                                    main.post(() -> {
                                        if (signal != null) signal.send(new JSONObjectBuilder().put("t", "answer").put("sdp", d.description).json);
                                    });
                                }
                            }, d);
                        }
                    }, new MediaConstraints());
                });
            }
        }, new SessionDescription(SessionDescription.Type.OFFER, sdp));
    }

    private void remoteReady() {
        remoteSet = true;
        for (IceCandidate c : earlyCandidates) added(pc.addIceCandidate(c));
        earlyCandidates.clear();
    }

    private final PeerConnection.Observer observer = new PeerConnection.Observer() {
        public void onSignalingChange(PeerConnection.SignalingState s) {
        }

        public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
            main.post(() -> iceState(s));
        }

        public void onIceConnectionReceivingChange(boolean b) {
        }

        public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
            main.post(() -> {
                if (s == PeerConnection.IceGatheringState.COMPLETE)
                    new Diagnostics.Row("call").note("ice gathered " + iceMs() + " ms: mine " + localKinds).log();
            });
        }

        public void onIceCandidate(IceCandidate c) {
            main.post(() -> {
                count(localKinds, CallPolicy.candKind(c.sdp));
                if (signal == null || state == State.ENDED) return;
                try {
                    signal.send(new JSONObject().put("t", "ice").put("c", new JSONObject().put("mid", c.sdpMid).put("idx", c.sdpMLineIndex).put("sdp", c.sdp)));
                } catch (Exception ignored) {
                }
            });
        }

        public void onIceCandidatesRemoved(IceCandidate[] c) {
        }

        public void onAddStream(MediaStream s) {
        }

        public void onRemoveStream(MediaStream s) {
        }

        public void onDataChannel(DataChannel d) {
        }

        public void onRenegotiationNeeded() {
        }

        @Override
        public void onTrack(RtpTransceiver t) {
            MediaStreamTrack track = t.getReceiver() == null ? null : t.getReceiver().track();
            if (track instanceof AudioTrack) remoteAudio = (AudioTrack) track;   // muted while this person talks on the loudspeaker
            if (track instanceof VideoTrack) {
                ((VideoTrack) track).addSink(remoteSink);
                main.post(() -> {
                    remoteVideo = true;
                    changed();
                });
            }
        }
    };

    private long iceMs() {
        if (iceT0 == 0) iceT0 = SystemClock.elapsedRealtime();
        return SystemClock.elapsedRealtime() - iceT0;
    }

    private void iceState(PeerConnection.IceConnectionState s) {
        if (state == State.ENDED) return;
        if (state != State.LIVE || s != PeerConnection.IceConnectionState.CONNECTED)
            new Diagnostics.Row("call").note("ice " + s + " at " + iceMs() + " ms; mine " + localKinds + "; theirs " + remoteKinds).log();
        switch (s) {
            case CONNECTED:
            case COMPLETED:
                if (state != State.LIVE) {
                    state = State.LIVE;
                    main.removeCallbacks(connectTimeout);
                    liveSince = SystemClock.elapsedRealtime();
                    captionsNote = "";
                    new Diagnostics.Row("call").workMs(beginAt > 0 ? liveSince - beginAt : 0).note("live (" + (outgoing ? "dial" : "answer") + " to connected)").log();
                    main.postDelayed(this::logRoute, 3000);
                    net.restart(liveSince);
                    main.postDelayed(measure, CallNet.EVERY_MS);
                    startReader();
                    if (low) applyNet();   // their phone asked for it just before this one was live
                    if (partner != null) partner.live();
                } else if (reconnecting) {
                    new Diagnostics.Row("call").note("reconnected").log();
                    net.restart(SystemClock.elapsedRealtime());
                }
                reconnecting = false;
                main.removeCallbacks(lostTimeout);
                break;
            case DISCONNECTED:
                if (!reconnecting) main.postDelayed(() -> {   // a hang-up also passes through here: count only real drops
                    if (reconnecting && state == State.LIVE) {
                        reconnects++;
                        new Diagnostics.Row("call").note("connection dropped (" + reconnects + ")").log();
                    }
                }, 2000);
                if (!reconnecting && state == State.LIVE) {
                    main.removeCallbacks(lostTimeout);
                    main.postDelayed(lostTimeout, lostMs());
                    iceRestarts = 0;
                    main.removeCallbacks(iceRestart);
                    main.postDelayed(iceRestart, 2500);   // build 10: don't just wait; find a new path
                }
                reconnecting = true;   // often comes back by itself (Wi-Fi to mobile data)
                break;
            case FAILED:
                if (state != State.LIVE) {   // never connected: say which pairs were tried, then end
                    failedPairs(() -> end("The connection was lost.", "संपर्क तुटला.", true));
                    return;
                }
                // build 10: once live, a failed path is not the end: try a fresh one until lostMs() runs out
                if (!reconnecting) {
                    reconnecting = true;
                    main.removeCallbacks(lostTimeout);
                    main.postDelayed(lostTimeout, lostMs());
                }
                main.removeCallbacks(iceRestart);
                main.post(iceRestart);
                break;
            default:
                break;
        }
        changed();
    }

    private boolean reconnecting;
    private boolean lineRefused;

    private long lostMs() {
        return lineRefused ? CallNet.LOST_REFUSED_MS : CallNet.LOST_MS;
    }

    private int iceRestarts;
    /**
     * Build 10: after a drop the CALLER asks for fresh network paths (ICE restart: a new offer through the relay);
     * the other phone answers it as usual. Again and again (restartEvery) while the call is still down.
     */
    private final Runnable iceRestart = this::restartIceNow;

    private void restartIceNow() {
        if (!reconnecting || state != State.LIVE || pc == null) return;
        iceRestarts++;
        if (outgoing) {
            new Diagnostics.Row("call").note("ice restart (" + iceRestarts + ")").log();
            try {
                pc.restartIce();
            } catch (Throwable ignored) {
            }
            makeOffer(true);
        }
        main.removeCallbacks(iceRestart);
        main.postDelayed(iceRestart, CallNet.restartEvery(iceRestarts));
    }
    private final Runnable lostTimeout = () -> {
        if (reconnecting && state != State.ENDED) end("The connection was lost.", "संपर्क तुटला.", true);
    };

    // ------------------------------------------------------------------------------------------- captions

    private boolean captionsWanted() {
        return !captionsOff && state == State.LIVE && micOpen();
    }

    /** Gappa's speech model for the language this person speaks (loads while the call connects). */
    private boolean modelAsked;

    private void loadSpeechModel() {
        modelAsked = true;
        new Diagnostics.Row("call").note("speech model " + (meMarathi ? "mr" : "en") + (((Global) app).getSpeechRecognizer() == null ? " loading" : " ready")).log();
        Global g = (Global) app;
        String lang = meMarathi ? Global.MARATHI : Global.ENGLISH;
        if (g.getSpeechRecognizer() == null) {
            g.initializeSpeechRecognizer(new NeuralNetworkApi.InitListener() {
                public void onInitializationFinished() {
                    Recognizer r = g.getSpeechRecognizer();
                    if (r != null) r.preload(lang);
                }

                public void onError(int[] reasons, long value) {
                    main.post(() -> {
                        captionsNote = pick("Captions are off: the speech model isn't on this phone.", "मथळे बंद: आवाज मॉडेल या फोनवर नाही.");
                        captionsOff = true;
                        changed();
                    });
                }
            });
        } else {
            g.getSpeechRecognizer().preload(lang);
        }
    }

    /** What the microphone heard (audio thread). The test partner's lines are captioned from their known text instead. */
    private void micSound(byte[] data, int channels, int rate) {
        if (partner == null && captionsWanted()) cutter.pcm16(data, channels, rate);
    }

    /** From the cutter (audio thread): one finished phrase. */
    private void phrase(float[] audio) {
        main.post(() -> {
            if (state != State.LIVE || captionsOff || muted()) return;   // build 8 (B4): nothing after mute
            if (phrases.size() >= 3) phrases.pollFirst();   // behind: the oldest phrase is the least useful
            phrases.addLast(audio);
            if (!recWaiting) recogniseNext();
        });
    }

    private void recogniseNext() {
        float[] a = phrases.pollFirst();
        if (a == null || state == State.ENDED || captionsOff) {
            phrases.clear();
            return;
        }
        Recognizer r = ((Global) app).getSpeechRecognizer();
        if (r == null) {   // still loading: try again shortly (and make sure loading was started)
            if (!modelAsked) loadSpeechModel();
            phrases.addFirst(a);
            main.postDelayed(() -> {
                if (!recWaiting) recogniseNext();
            }, 700);
            return;
        }
        if (recognizer != r || recListener == null) {
            if (recognizer != null && recListener != null) recognizer.removeCallback(recListener);   // builds before 13 listened to everything
            recognizer = r;
            recListener = new RecognizerListener() {
                public void onSpeechRecognizedResult(String text, String languageCode, double confidence, boolean isFinal) {
                    main.post(() -> recognised(text, confidence));   // review A2: the flag and the result are handled on the main thread only
                }

                public void onError(int[] reasons, long value) {
                    main.post(() -> {
                        if (!recWaiting) return;
                        if (rechecking) {   // mr126: the other model failed: the first hearing stands
                            recognised("", Double.NEGATIVE_INFINITY);
                            return;
                        }
                        recWaiting = false;
                        recogniseNext();
                    });
                }
            };
            // ChatGPT build-12 review A5: not added as a general listener any more; each phrase is an owned request below
        }
        recWaiting = true;
        // build 8 (review A2): the recogniser is shared with the rest of the app and its results carry no request id. The
        // call remembers what it asked for (language, speech epoch) and only takes a result while that request is open.
        reqMarathi = meMarathi;
        reqEpoch = speechEpoch;
        reqAt = SystemClock.elapsedRealtime();
        reqAudio = a;
        rechecking = false;
        r.setMessagingUse(false);   // a call is a conversation: the model stays loaded between phrases
        r.recognizeFor(recListener, a, 1, meMarathi ? Global.MARATHI : Global.ENGLISH);
    }

    private boolean reqMarathi;
    private int reqEpoch;
    private long reqAt;
    // mr126: a line that doesn't sound like this person's language is heard again in the other one (CallPolicy.DOUBT)
    private float[] reqAudio;
    private boolean rechecking;
    private String firstText = "";
    private double firstScore;
    /** Doubtful lines with words in them: the other speech model is only loaded after the second one. */
    private int doubts;
    private int doubtsInRow;

    /** True when the open line was sent to the other language's recogniser (its answer comes back here). */
    private boolean recheck(String text, double score) {
        boolean words = text != null && !text.trim().isEmpty() && !text.equals(Recognizer.UNDEFINED_TEXT);
        if (partner != null || reqAudio == null) return false;
        if (!CallPolicy.doubtful(score)) {
            doubtsInRow = 0;
            return false;
        }
        if (words) {
            doubts++;
            doubtsInRow++;
        }
        // a small phone holds one speech model at a time (changing takes 10 s and more): it only suggests the switch
        if (doubts < 2 || CallMemory.small(app) || recognizer == null) return false;
        firstText = text;
        firstScore = score;
        rechecking = true;
        recWaiting = true;
        recognizer.recognizeFor(recListener, reqAudio, 1, reqMarathi ? Global.ENGLISH : Global.MARATHI);
        return true;
    }

    /** What the screen says when this person seems to be speaking the other language and this phone can't follow. */
    private String speakHint() {
        if (doubtsInRow < 2 || partner != null || !CallMemory.small(app)) return "";
        String way = meMarathi ? pick("Speaking English? Tap ⋯, then I'm speaking: English.", "इंग्रजीत बोलताय? ⋯ दाबा आणि “मी बोलतो” मध्ये इंग्रजी निवडा.")
                : pick("Speaking Marathi? Tap ⋯, then I'm speaking: Marathi.", "मराठीत बोलताय? ⋯ दाबा आणि “मी बोलतो” मध्ये मराठी निवडा.");
        return way;
    }

    /** A recogniser result for the open request (main thread). Stale ones (muted, language switched, call over) are dropped. */
    private void recognised(String text, double score) {
        if (!recWaiting) return;   // not ours (another part of the app asked), or already answered
        recWaiting = false;
        if (state == State.ENDED) return;
        if (rechecking) {
            rechecking = false;
            boolean other = CallPolicy.otherWins(firstScore, score);
            new Diagnostics.Row("call_heard_again").engine(reqMarathi ? "en" : "mr").note(String.format(java.util.Locale.US, "score %.3f against %.3f: %s", score, firstScore,
                    other ? "other language kept" : "first kept")).log();
            if (other) reqMarathi = !reqMarathi;   // the words, and the language they are sent as
            else text = firstText;
        } else if (reqEpoch == speechEpoch && !muted() && recheck(text, score)) {
            new Diagnostics.Row("call_heard").engine(reqMarathi ? "mr" : "en").chars(text == null ? 0 : text.length())
                    .note(String.format(java.util.Locale.US, "score %.3f, heard again in the other language", score)).log();
            return;
        } else {
            // mr122 (a 25-min test of Marathi through the English recogniser): the recogniser's own score per phrase (no text)
            new Diagnostics.Row("call_heard").engine(reqMarathi ? "mr" : "en").chars(text == null ? 0 : text.length())
                    .note(String.format(java.util.Locale.US, "score %.3f", score)).log();
        }
        if (reqEpoch == speechEpoch && !muted()) heard(text, reqMarathi);
        else new Diagnostics.Row("call").note("dropped a phrase recognised after mute or a language switch").log();
        reqAudio = null;
        recogniseNext();
    }

    /** spokenMr: the language the words are in (the test partner's script is always Marathi, whatever this chat's setting). */
    private void heard(String text, boolean spokenMr) {
        String raw = text == null ? "" : text.trim();
        if (raw.isEmpty() || raw.equals(Recognizer.UNDEFINED_TEXT) || state == State.ENDED) return;
        String fixed = nie.translator.rtranslator.culture.AsrFixes.apply(app, raw, spokenMr ? "mr" : "en");
        final String said = CallPolicy.collapseLoops(fixed);   // mr122: recogniser loops on room noise
        if (!said.equals(fixed.trim())) {
            new Diagnostics.Row("call").chars(fixed.length()).note(said.isEmpty() ? "dropped a repeated-word loop (noise)" : "cut a repeated-word loop").log();
            if (said.isEmpty()) return;
        }
        Line l = new Line("c" + (++lineNo), true, spokenMr);
        l.said = said;
        l.saidAt = SystemClock.elapsedRealtime();
        addLine(l);
        sendData(new JSONObjectBuilder().put("k", "said").put("id", l.id).put("mr", spokenMr).put("text", said).json);
        final boolean marathi = spokenMr;
        if (sameLanguage(marathi)) {
            l.asSaid = true;
            return;
        }   // they read it as said: nothing to translate (their phone still sends "read")
        // review A3: the context is copied here on the main thread (the caption lines change only here)
        final boolean slow = careful, cloud = myCloud();
        final List<String> ctx = recentMine(l, slow ? 12 : 4);
        final String me = Me.asSender(app), them = peerName;
        final long queuedAt = SystemClock.elapsedRealtime();
        try {
            captions.execute(() -> translateMine(l, said, marathi, me, them, ctx, slow, cloud, queuedAt));
        } catch (java.util.concurrent.RejectedExecutionException ended) {
            // the call is over
        }
    }

    /** This phone's own words: Claude if allowed (waiting at most 4 s, or 15 s on a Hard topic), else the phone's model. */
    private void translateMine(Line l, String said, boolean marathi, String me, String them, List<String> ctx, boolean slow, boolean cloud, long queuedAt) {
        {
            long t0 = SystemClock.elapsedRealtime();
            String tr = null;
            boolean byClaude = false;
            if (state == State.ENDED) return;
            boolean stale = t0 - queuedAt > STALE_MS;
            if (stale) new Diagnostics.Row("call_caption").note("waited " + (t0 - queuedAt) / 1000 + " s for its turn: offline only").log();
            Future<String> f = null;
            // ChatGPT build-12 review A6: if they withdrew consent while this line waited, their lines leave the context
            if (!CallPolicy.theirWordsToClaude(true, theirCloud, iShare)) ctx.removeIf(x -> x.startsWith("Listener: "));
            if (cloud && !stale && l.translated.isEmpty()) try {
                f = claude.submit(() -> ClaudeTranslator.caption(app, said, marathi, me, them, ctx, slow));
                tr = f.get(slow ? CAREFUL_WAIT_MS : CLAUDE_WAIT_MS, TimeUnit.MILLISECONDS);
                byClaude = tr != null;
            } catch (Throwable late) {
                if (f != null) f.cancel(true);   // no late swap during a call (decided 12-19): it would move text under their eyes
            }
            if (state == State.ENDED) return;
            if (!l.translated.isEmpty()) return;   // their phone translated it meanwhile: nothing more to do
            if (tr == null) {
                try {
                    tr = ChatTranslate.translate(app, said, marathi);
                } catch (Throwable e) {
                    tr = "";
                }
            }
            final String out = tr == null ? "" : tr.trim();
            final boolean c = byClaude;
            // only the phone's own translation: give the listener's phone a chance to do better first
            // build 8: when nobody's Claude will translate these words (offline only, no shared offer), no point waiting
            long wait = c || !cloud && !theyShare ? 0 : Math.max(0, OFFLINE_AFTER_MS - (SystemClock.elapsedRealtime() - t0));
            new Diagnostics.Row("call_caption").workMs(SystemClock.elapsedRealtime() - t0).chars(said.length())
                    .note((marathi ? "mr>en" : "en>mr") + (c ? " claude" : out.isEmpty() ? " none" : " offline")).log();
            main.postDelayed(() -> {
                if (!l.translated.isEmpty() || state == State.ENDED) return;   // the listener's phone translated it first: that's what they saw
                l.translated = out;
                l.translatedByClaude = c;
                changed();
                sendData(new JSONObjectBuilder().put("k", "tr").put("id", l.id).put("text", out).put("claude", c).json);
            }, wait);
        }
    }

    private List<String> recentMine(Line except) {
        return recentMine(except, 4);
    }

    /** Context for my own words: the last n lines; theirs only when they allow Claude (build 8, A1). Main thread. */
    private List<String> recentMine(Line except, int n) {
        boolean theirsToo = CallPolicy.theirWordsToClaude(true, theirCloud, iShare);
        List<String> out = new ArrayList<>();
        for (int i = Math.max(0, lines.size() - n); i < lines.size(); i++) {
            Line l = lines.get(i);
            if (l == except || !l.mine && !theirsToo) continue;
            out.add((l.mine ? "Speaker" : "Listener") + ": " + l.said);
        }
        return out;
    }

    private void onData(String s) {
        if (state == State.ENDED) return;
        try {
            JSONObject o = new JSONObject(s);
            switch (o.optString("k")) {
                case "bye":   // build 10: their hang-up, through the call itself
                    end("Call ended.", "कॉल संपला.", false);
                    return;
                case "talk":
                    theyTalk = o.optBoolean("on");
                    break;
                case "hello":   // the language they read: no translation when they read the language I speak
                    theyReadMarathi = o.optBoolean("readsMr");
                    theirCloud = o.optBoolean("cloud", false);   // an older build says nothing: treat as no
                    theirCloudKnown = o.has("cloud");
                    theyTooSmall = o.optBoolean("small", false);
                    theyConfirm = o.optBoolean("got", false);
                    knowTheirLanguage = true;
                    if (!helloSent) sayHello();
                    break;
                case "careful":   // they turned careful mode on or off: both phones follow
                    careful = o.optBoolean("on");
                    carefulByThem = careful;
                    new Diagnostics.Row("call").note("careful mode " + (careful ? "on" : "off") + " (their phone)").log();
                    break;
                case "low":   // mr131: they switched low service mode on or off: both phones follow
                    if (low != o.optBoolean("on")) {
                        low = o.optBoolean("on");
                        if (low) cameraWanted = false;
                        new Diagnostics.Row("call").note("low service " + (low ? "on" : "off") + " (their phone)").log();
                        applyNet();
                    }
                    break;
                case "cam":
                    theirCameraOff = o.optBoolean("off");
                    theirSignalWeak = theirCameraOff && o.optBoolean("weak");
                    break;
                case "share": {   // build 8: "translate both sides with my Claude"
                    String a = o.optString("a");
                    if ("offer".equals(a) && CallPolicy.askAboutOffer(myCloud(), theyShare)) offerFromThem = true;
                    else if ("offer".equals(a) && myCloud()) sendData(new JSONObjectBuilder().put("k", "share").put("a", "decline").json);   // I have my own
                    else if ("accept".equals(a) && myOfferPending) {
                        myOfferPending = false;
                        iShare = true;
                        new Diagnostics.Row("call").note("they accepted: this phone translates both sides").log();
                    } else if ("decline".equals(a)) {
                        myOfferPending = false;
                        shareDeclinedAt = SystemClock.elapsedRealtime();
                    } else if ("stop".equals(a)) {
                        iShare = theyShare = offerFromThem = myOfferPending = false;
                    } else return;
                    break;
                }
                case "said": {
                    String id = o.optString("id");
                    if (id.isEmpty() || find(id, false) != null) return;   // already came the other way
                    Line l = new Line(id, false, o.optBoolean("mr"));
                    l.said = cap(o.optString("text"));
                    l.saidAt = SystemClock.elapsedRealtime();
                    if (l.said.isEmpty()) return;
                    addLine(l);
                    sendData(new JSONObjectBuilder().put("k", "got").put("id", l.id).json);   // Gappa before mr138 ignores this
                    if (partner != null) partner.theySaid();
                    if (l.marathi == MyLanguage.isMarathi(app)) {   // said in the language I read: nothing to translate
                        theirLastLineAt = SystemClock.elapsedRealtime();
                        main.postDelayed(() -> {
                            if (state == State.LIVE && lines.contains(l)) sendData(new JSONObjectBuilder().put("k", "read").put("id", l.id).json);
                        }, readMs(l.said));
                    } else {
                        reader.expect(l.id, l.saidAt + (careful ? CAREFUL_LISTENER_AFTER_MS : LISTENER_AFTER_MS) + 8000);   // read in the order it was said
                        main.postDelayed(() -> translateHere(l), careful ? CAREFUL_LISTENER_AFTER_MS : LISTENER_AFTER_MS);
                    }
                    break;
                }
                case "tr": {
                    boolean mine = o.optBoolean("forYou");   // the listener's phone translated one of my lines
                    Line l = find(o.optString("id"), mine);
                    String text = cap(o.optString("text"));
                    if (l == null || text.isEmpty()) return;
                    if (!mine && !l.translated.isEmpty()) return;   // first translation stays (no swap under their eyes)
                    l.translated = text;
                    l.translatedByClaude = o.optBoolean("claude");
                    if (!mine) {
                        theirLastLineAt = SystemClock.elapsedRealtime();
                        new Diagnostics.Row("call_caption_seen").workMs(theirLastLineAt - l.saidAt).chars(l.said.length())
                                .note((l.marathi ? "mr>en" : "en>mr") + " translated by their phone" + (l.translatedByClaude ? " claude" : " offline")).log();
                        shown(l);
                    }
                    break;
                }
                case "got": {   // my words are on their phone
                    Line l = find(o.optString("id"), true);
                    if (l == null || l.got) return;
                    l.got = true;
                    new Diagnostics.Row("call_line_got").workMs(SystemClock.elapsedRealtime() - l.saidAt).log();
                    break;
                }
                case "read": {   // their phone had time to read one of my lines
                    Line l = find(o.optString("id"), true);
                    if (l == null || l.read) return;
                    l.read = l.got = true;   // an older Gappa sends only this one
                    break;
                }
                case "react": {   // Got it / Say again / Slower
                    String r = o.optString("r");
                    if (!REACTIONS.contains(r)) return;
                    reaction = r;
                    reactionAt = SystemClock.elapsedRealtime();
                    reactionsGot++;
                    buzz();
                    if (partner != null && "again".equals(r)) partner.again();
                    break;
                }
                default:
                    return;
            }
            changed();
        } catch (Exception ignored) {
        }
    }

    private long shareDeclinedAt;

    /** They said no to my offer in the last few seconds (the screen shows it once). */
    public boolean shareJustDeclined() {
        return shareDeclinedAt > 0 && SystemClock.elapsedRealtime() - shareDeclinedAt < 4000;
    }

    private Line find(String id, boolean mine) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            Line l = lines.get(i);
            if (l.mine == mine && l.id.equals(id)) return l;
        }
        return null;
    }

    /** Their words arrived but no translation yet: this phone translates them (it may have the better connection). */
    private void translateHere(Line l) {
        if (state == State.ENDED || !l.translated.isEmpty() || !lines.contains(l)) return;
        final String said = l.said, me = Me.asSender(app), them = peerName;
        final boolean marathi = l.marathi;
        final List<String> earlier = new ArrayList<>();
        for (int i = Math.max(0, lines.size() - (careful ? 13 : 5)); i < lines.size(); i++) {
            Line e = lines.get(i);
            if (e != l) earlier.add((e.mine ? "Listener" : "Speaker") + ": " + e.said);
        }
        // build 8 (A1): their words go to Claude from here only if they allow it or accepted my offer
        final boolean toClaude = theirWordsToClaude(), slow = careful;
        try {
            claude.execute(() -> {   // not the "captions" queue: this phone may be translating its own words there
                long t0 = SystemClock.elapsedRealtime();
                if (state == State.ENDED || !l.translated.isEmpty()) return;   // review A3: re-check just before the request
                // ChatGPT build-12 review A6: consent checked again right before the request (they may have said stop)
                String tr = toClaude && theirWordsToClaude() ? ClaudeTranslator.caption(app, said, marathi, them, me, earlier, slow) : null;
                boolean c = tr != null;
                main.post(() -> {
                    if (!l.translated.isEmpty() || state == State.ENDED) return;
                    if (c) use(l, tr, true, t0);
                    else main.postDelayed(() -> {   // no Claude here either: the speaker's phone may still send one
                        if (!l.translated.isEmpty() || state == State.ENDED) return;
                        try {
                            exec(() -> {
                                String off;
                                try {
                                    off = ChatTranslate.translate(app, said, marathi);
                                } catch (Throwable e) {
                                    off = "";
                                }
                                final String o2 = off == null ? "" : off.trim();
                                main.post(() -> {
                                    if (l.translated.isEmpty() && !o2.isEmpty() && state != State.ENDED) use(l, o2, false, t0);
                                });
                            });
                        } catch (Throwable ignored) {
                        }
                    }, Math.max(0, OFFLINE_AFTER_MS + 1500 - LISTENER_AFTER_MS - (SystemClock.elapsedRealtime() - t0)));
                });
            });
        } catch (Throwable ignored) {   // the call ended meanwhile
        }
    }

    private void use(Line l, String tr, boolean claude, long t0) {
        l.translated = tr.trim();
        l.translatedByClaude = claude;
        theirLastLineAt = SystemClock.elapsedRealtime();
        new Diagnostics.Row("call_caption_seen").workMs(theirLastLineAt - l.saidAt).chars(l.said.length())
                .note((l.marathi ? "mr>en" : "en>mr") + " translated here (listener)" + (claude ? " claude" : " offline")).log();
        shown(l);
        changed();
        // tell the speaker's phone, so its "You: … → …" shows what this screen showed
        sendData(new JSONObjectBuilder().put("k", "tr").put("id", l.id).put("text", l.translated).put("claude", claude).put("forYou", true).json);
    }

    private static String cap(String s) {
        s = s == null ? "" : s.trim();
        return s.length() > 600 ? s.substring(0, 600) : s;
    }

    private void addLine(Line l) {
        lines.add(l);
        while (lines.size() > 600) lines.remove(0);   // mr131: over an hour of talk (was 60); memory only, nothing is kept after the call
        changed();
    }

    private void sendData(JSONObject o) {
        if (o == null) return;
        if (channel != null && channel.state() == DataChannel.State.OPEN) {
            try {
                channel.send(new DataChannel.Buffer(ByteBuffer.wrap(o.toString().getBytes(StandardCharsets.UTF_8)), false));
            } catch (Throwable ignored) {
            }
        }
        // captions also go through the relay: when the call's own connection is choppy the few bytes of text still
        // arrive (owner 12-19); the other phone drops whichever copy comes second. "talk" is too chatty for this.
        if (signal != null && !"talk".equals(o.optString("k")))
            signal.send(new JSONObjectBuilder().put("t", "cap").put("d", o).json);
    }

    private boolean lastTalk;

    /** Called by the screen about 5 times a second: tells the other phone when this person is speaking. */
    void tick() {
        if (state != State.LIVE || cutter == null) return;
        checkSent();
        boolean talk = partner != null ? partnerTalk : cutter.speaking() && captionsWanted();
        long now = SystemClock.elapsedRealtime();
        // mr122 (tablet on loudspeaker): while this person is
        // talking, their voice is silenced on this phone, so it can't leak into the mic and be captioned as this person.
        // Headsets don't leak, so they keep hearing both. Back on SELF_MUTE_HANGOVER_MS after this person stops.
        boolean mine = partner == null && cutter.speaking() && captionsWanted() && !soundInHeadset();
        if (mine) selfMuteUntil = now + SELF_MUTE_HANGOVER_MS;
        boolean mute = now < selfMuteUntil;
        if (mute != selfMuted) {
            selfMuted = mute;
            applyVolume();
        }
        if (talk && theyTalk) {   // both talking at once: each phone still captions its own speaker, but nobody can read
            if (overlapFrom == 0) overlapFrom = now;
            else if (now - overlapFrom >= OVERLAP_MS && overlapAt < overlapFrom) {
                overlapAt = now;
                overlaps++;
            }
            if (overlapAt >= overlapFrom) overlapAt = now;
        } else overlapFrom = 0;
        if (talk != lastTalk) {
            lastTalk = talk;
            sendData(new JSONObjectBuilder().put("k", "talk").put("on", talk).json);
        }
    }

    // ------------------------------------------------------------------------------------------- controls

    void setMuted(boolean m) {
        muted = m;
        applyMic();
        if (m) {
            dropSpeech("mute");
            sent.forget();
        }
        changed();
    }

    /** Hold-to-talk (optional, owner 12-19): the mic is open only while the button is held. */
    void setHoldMode(boolean on) {
        holdMode = on;
        holding = false;
        applyMic();
        if (on) dropSpeech(null);
        changed();
    }

    void hold(boolean down) {
        hold(down, false);
    }

    /** cancelled: the press was interrupted (finger slid off, screen left): what was held is dropped, not sent (review B4). */
    void hold(boolean down, boolean cancelled) {
        if (down && !pushToTalk()) return;
        holding = down;   // letting go always counts, so a press can't outlive the button
        if (down) stopReading();
        if (down) {
            sent.press(SystemClock.elapsedRealtime());
            pressLine = lineNo;
        } else if (cancelled) sent.forget();
        else sent.release(SystemClock.elapsedRealtime(), micAllowed && !muted && !captionsOff);   // (the mic has just closed: captionsWanted() says no already)
        applyMic();
        if (talkOnly()) buzz(down ? 60 : 25);
        if (!down && cancelled) dropSpeech("hold cancelled");
        else if (!down && cutter != null) cutter.flush();   // releasing the button ends the phrase at once
        changed();
    }

    boolean theyConfirm() {
        return theyConfirm;
    }

    /** What the button says about the last thing said with it (CallSent). */
    int sentPhase() {
        return holding ? CallSent.NONE : sent.phase();
    }

    private void checkSent() {
        int said = 0, open = 0;
        for (Line l : lines) {
            if (!l.mine || Integer.parseInt(l.id.substring(1)) <= pressLine) continue;
            said++;
            if (!l.got) open++;
        }
        if (!sent.update(SystemClock.elapsedRealtime(), said, open, recWaiting || !phrases.isEmpty(), theyConfirm)) return;
        int p = sent.phase();
        if (p != CallSent.NONE) {
            new Diagnostics.Row("call_sent").note(p == CallSent.ARRIVED ? "arrived" : p == CallSent.LATE ? "not confirmed" : "no words").log();
            if (talkOnly()) sentSound(p == CallSent.ARRIVED);
        }
        changed();
    }

    /**
     * For someone who listens instead of reading: two short beeps when it arrived, one low one when it didn't. Only while
     * their words are read aloud: the mic is closed then unless the button is held, so the beeps never go into the call.
     */
    private void sentSound(boolean ok) {
        if (ok) buzz(25);
        else buzz(200);
        try {
            android.media.ToneGenerator g = new android.media.ToneGenerator(android.media.AudioManager.STREAM_VOICE_CALL, 50);
            g.startTone(ok ? android.media.ToneGenerator.TONE_PROP_ACK : android.media.ToneGenerator.TONE_PROP_NACK, 400);
            main.postDelayed(g::release, 700);
        } catch (Throwable ignored) {   // no tone on this phone: the button still says it
        }
    }

    /** The one place that opens or closes the mic: worked out afresh each time, so nothing can leave it closed. */
    private void applyMic() {
        if (audioTrack != null) audioTrack.setEnabled(micOpen());
    }

    private boolean micOpen() {
        return CallReader.micOpen(micAllowed, talkOnly(), holdMode, holding, muted);
    }

    /** Reading aloud is on and has a voice (or is starting one): this person is heard only while they hold the button. */
    public boolean talkOnly() {
        return reader.on() && voiceState <= CallVoice.READY;
    }

    /** The button on the call screen is there: they chose Hold to talk, or their words are read aloud. */
    public boolean pushToTalk() {
        return holdMode || talkOnly();
    }

    /** Build 8 (review B4): words not yet captioned are thrown away, including a phrase the recogniser is working on. */
    private void dropSpeech(String why) {
        speechEpoch++;
        if (cutter != null) cutter.drop();
        phrases.clear();
        // (lines already written down were sent to them as said: those still get their translation)
        if (why != null) new Diagnostics.Row("call").note("speech dropped: " + why).log();
    }

    void setCameraOff(boolean off) {
        cameraOff = off;
        // mr131: turning the camera on while Gappa had paused it is this person's wish: it stays on for this call
        if (!off && pictureOff) {
            cameraWanted = true;
            pictureOff = false;
        }
        applyCamera();
    }

    /** The camera and what the other phone is told, after the person or low service mode changed something. */
    private void applyCamera() {
        final boolean off = cameraOff();
        if (off == cameraIsOff) {
            changed();
            return;
        }
        cameraIsOff = off;
        if (videoTrack != null) videoTrack.setEnabled(!off);
        sendData(new JSONObjectBuilder().put("k", "cam").put("off", off).put("weak", off && pictureOff).json);
        try {
            if (capturer != null) {
                if (off) capturer.stopCapture();
                else capturer.startCapture(640, 480, 24);
            }
        } catch (Throwable ignored) {
        }
        changed();
    }

    // ------------------------------------------------------------------------------------------- low service mode (mr131)

    private final CallNet net = new CallNet();
    private org.webrtc.RtpSender videoSender;
    /** The button in the call menu: no picture either way, on both phones. */
    private boolean low;
    /** Gappa paused the picture (weak signal or the button), not the person. cameraIsOff: what the camera does now. */
    private boolean pictureOff, cameraIsOff, cameraWanted;
    private boolean smallPicture, hadPicture;
    private Integer fullBitrate, fullFramerate;
    private Double fullScale;
    private long inLost = -1, inGot;
    // for one line in the log per minute
    private int netN, rttMax = -1, kbpsMin = -1;
    private long rttSum, netLoggedAt;
    private double lossMax = -1, inLossMax = -1;

    public boolean lowMode() {
        return low;
    }

    /** What the screen says: CallNet.GOOD, WEAK or VERY_WEAK. */
    public int signal() {
        return state == State.LIVE ? net.level() : CallNet.GOOD;
    }

    /** My picture is off because of the signal or the button, not by my own choice. */
    public boolean pictureOff() {
        return pictureOff && !cameraOff;
    }

    /** Their phone paused their picture by itself: the signal at their end is too weak for it. */
    public boolean theirSignalWeak() {
        return theirSignalWeak;
    }

    void setLow(boolean on) {
        if (low == on) return;
        low = on;
        if (on) cameraWanted = false;
        new Diagnostics.Row("call").note("low service " + (on ? "on" : "off")).log();
        sendData(new JSONObjectBuilder().put("k", "low").put("on", on).json);
        applyNet();
    }

    private final Runnable measure = this::measureNow;

    private void measureNow() {
        final PeerConnection p = pc;
        if (p == null || state != State.LIVE) return;
        main.removeCallbacks(measure);
        main.postDelayed(measure, CallNet.EVERY_MS);
        if (reconnecting) return;
        try {
            p.getStats(report -> {
                int rtt = -1, kbps = -1;
                double loss = -1;
                long lost = -1, got = 0;
                try {
                    java.util.Map<String, RTCStats> m = report.getStatsMap();
                    RTCStats pair = null;
                    for (RTCStats st : m.values()) {
                        java.util.Map<String, Object> v = st.getMembers();
                        if ("transport".equals(st.getType()) && v.get("selectedCandidatePairId") != null)
                            pair = m.get(String.valueOf(v.get("selectedCandidatePairId")));
                        else if ("remote-inbound-rtp".equals(st.getType()) && "audio".equals(v.get("kind")) && v.get("fractionLost") instanceof Number)
                            loss = ((Number) v.get("fractionLost")).doubleValue();
                        else if ("inbound-rtp".equals(st.getType()) && "audio".equals(v.get("kind"))
                                && v.get("packetsLost") instanceof Number && v.get("packetsReceived") instanceof Number) {
                            lost = ((Number) v.get("packetsLost")).longValue();
                            got = ((Number) v.get("packetsReceived")).longValue();
                        }
                    }
                    if (pair != null) {
                        Object r = pair.getMembers().get("currentRoundTripTime"), b = pair.getMembers().get("availableOutgoingBitrate");
                        if (r instanceof Number) rtt = (int) Math.round(((Number) r).doubleValue() * 1000);
                        if (b instanceof Number) kbps = (int) (((Number) b).doubleValue() / 1000);
                    }
                } catch (Throwable ignored) {
                }
                final int fr = rtt, fk = kbps;
                final double fl = loss;
                final long lo = lost, go = got;
                main.post(() -> measured(fr, fl, fk, lo, go));
            });
        } catch (Throwable ignored) {
        }
    }

    private void measured(int rtt, double loss, int kbps, long lost, long got) {
        if (state != State.LIVE || reconnecting) return;
        int[] pretend = TestMic.net();   // Gappa Test only
        if (pretend != null) {
            rtt = pretend[0];
            loss = pretend[1] < 0 ? -1 : pretend[1] / 100.0;
            kbps = pretend[2];
        }
        long now = SystemClock.elapsedRealtime();
        boolean picture = video && !cameraOff();
        if (picture && !hadPicture) net.restart(now);   // the estimate shrank while there was no picture to send
        hadPicture = picture;
        int before = net.level(), level = net.add(now, rtt, loss, kbps, picture);
        double in = -1;   // their sound that didn't arrive here since the last look: for the log only, their phone acts on it
        if (lost >= 0) {
            if (inLost >= 0 && got - inGot + lost - inLost > 0) in = Math.max(0, (lost - inLost) / (double) (got - inGot + lost - inLost));
            inLost = lost;
            inGot = got;
        }
        if (rtt >= 0) {
            netN++;
            rttSum += rtt;
            rttMax = Math.max(rttMax, rtt);
        }
        if (picture && kbps >= 0) kbpsMin = kbpsMin < 0 ? kbps : Math.min(kbpsMin, kbps);
        lossMax = Math.max(lossMax, loss);
        inLossMax = Math.max(inLossMax, in);
        if (level != before || netLoggedAt == 0 || now - netLoggedAt >= 60_000) logNet(now, level);
        if (level != before) applyNet();
    }

    private void logNet(long now, int level) {
        new Diagnostics.Row("call").note("net level " + level + "; rtt " + (netN == 0 ? "?" : rttSum / netN + " ms, most " + rttMax + " ms")
                + "; lost out " + percent(lossMax) + ", in " + percent(inLossMax) + "; could send " + (kbpsMin < 0 ? "?" : kbpsMin + " kbps")).log();
        netLoggedAt = now;
        netN = 0;
        rttSum = 0;
        rttMax = kbpsMin = -1;
        lossMax = inLossMax = -1;
    }

    private static String percent(double part) {
        return part < 0 ? "?" : Math.round(part * 100) + " %";
    }

    /** Makes the picture fit the signal. With good signal and the button off, nothing here touches the call. */
    private void applyNet() {
        if (state != State.LIVE) return;
        if (video) {
            smallPicture(low || net.level() >= CallNet.WEAK);
            pictureOff = !cameraWanted && (low || net.level() >= CallNet.VERY_WEAK);
            applyCamera();
        } else changed();
    }

    private void smallPicture(boolean small) {
        if (small == smallPicture || videoSender == null || pc == null) return;
        try {
            org.webrtc.RtpParameters p = videoSender.getParameters();
            if (p == null || p.encodings.isEmpty()) return;
            org.webrtc.RtpParameters.Encoding e = p.encodings.get(0);
            if (small) {
                fullBitrate = e.maxBitrateBps;
                fullFramerate = e.maxFramerate;
                fullScale = e.scaleResolutionDownBy;
                e.maxBitrateBps = 150_000;
                e.maxFramerate = 12;
                e.scaleResolutionDownBy = 2.0;
            } else {
                e.maxBitrateBps = fullBitrate;
                e.maxFramerate = fullFramerate;
                e.scaleResolutionDownBy = fullScale == null ? Double.valueOf(1.0) : fullScale;
            }
            if (videoSender.setParameters(p)) smallPicture = small;
            else new Diagnostics.Row("call").note("picture size refused").log();
        } catch (Throwable t) {
            new Diagnostics.Row("call").note("picture size failed: " + t.getClass().getSimpleName()).log();
        }
    }

    void switchCamera() {
        if (capturer == null) return;
        capturer.switchCamera(new CameraVideoCapturer.CameraSwitchHandler() {
            public void onCameraSwitchDone(boolean front) {
                main.post(() -> {
                    frontCamera = front;
                    changed();
                });
            }

            public void onCameraSwitchError(String e) {
            }
        });
    }

    @SuppressWarnings("deprecation")
    void setSpeaker(boolean on) {
        speaker = on;
        if (audio == null) return;
        if (Build.VERSION.SDK_INT >= 31) {
            if (on) {
                for (android.media.AudioDeviceInfo d : audio.getAvailableCommunicationDevices())
                    if (d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        audio.setCommunicationDevice(d);
                        break;
                    }
            } else {
                AudioDeviceInfo h = headsetDevice();
                if (h != null) audio.setCommunicationDevice(h);   // "not speaker" = the headset when there is one
                else audio.clearCommunicationDevice();
            }
        } else {
            audio.setSpeakerphoneOn(on);
        }
        changed();
    }

    /** The language this person speaks on the call (switchable; remembered with the chat's mic language). */
    void setMeMarathi(boolean m) {
        if (m == meMarathi) return;
        meMarathi = m;
        doubts = doubtsInRow = 0;
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(app).edit().putString("chatSpeak:" + chat, m ? "mr" : "en").apply();
        dropSpeech(null);
        // mr122 (Fire tablet 2, 2.8 GB, 12-21 15:08 UTC: switching to Marathi loaded the 600M Marathi model while English was
        // still loaded, PSS 952 -> 1119 MB, lmkd killed Gappa mid-call): on a small phone free the old language FIRST
        Recognizer rec = ((Global) app).getSpeechRecognizer();
        if (CallMemory.held() && rec != null && state != State.ENDED && !captionsOff && partner == null) {
            rec.switchTo(m ? Global.MARATHI : Global.ENGLISH);
            new Diagnostics.Row("call").note("low-memory call: speech " + (m ? "en closed, mr loading" : "mr closed, en loading")).log();
        } else {
            CallMemory.keep(app, m);
            if (state != State.ENDED && !captionsOff && partner == null) loadSpeechModel();
        }
        changed();
    }

    /** The caller hung up (or gave up) before this phone answered. */
    void theyGaveUp() {
        if (state == State.RINGING_IN) {
            outcome = "missed";
            end("Missed call.", "कॉल चुकला.", true);
        }
    }

    /** Hang up (or decline, before answering). */
    void hangUp() {
        if (state == State.ENDED) return;
        if (state == State.RINGING_OUT) outcome = "noanswer";
        if (state == State.RINGING_IN) outcome = "declined";
        if (state == State.RINGING_OUT) exec(() -> ring("cancel"));
        if (state == State.LIVE) sendData(new JSONObjectBuilder().put("k", "bye").json);   // build 10: arrives even if the relay line is down
        if (signal != null) signal.send(new JSONObjectBuilder().put("t", state == State.RINGING_IN ? "decline" : "hangup").json);
        else if (state == State.RINGING_IN) CallRing.declineQuietly(app, chat, call);   // not answered: nothing was set up yet
        end("Call ended.", "कॉल संपला.", false);
    }

    private void end(String en, String mr, boolean problem) {
        if (state == State.ENDED) return;
        long secs = liveSince > 0 ? (SystemClock.elapsedRealtime() - liveSince) / 1000 : 0;
        new Diagnostics.Row("call").workMs(secs * 1000).note("end " + (problem ? "(" + en + ")" : "") + " live " + secs + " s; " + lineNo + " own captions; route "
                + (route.isEmpty() ? "?" : route) + "; drops " + reconnects + "; overlaps " + overlaps + "; replies sent " + reactionsSent + " got " + reactionsGot).log();
        state = State.ENDED;
        endReason = pick(en, mr);
        // build 8 (owner 12-19): one line in the chat for this call (type, length, missed); nothing said is kept
        try {
            String result = liveSince > 0 ? "ok" : outcome.isEmpty() ? "failed" : outcome;
            CallLog.add(app, chat, call, outgoing ? Chat.myId(app) : peerId, outgoing, CallLog.code(video, secs, outgoing, result));
        } catch (Throwable ignored) {
        }
        main.removeCallbacks(ringTimeout);
        main.removeCallbacks(ringInTimeout);
        main.removeCallbacks(lostTimeout);
        main.removeCallbacks(connectTimeout);
        main.removeCallbacks(measure);
        main.removeCallbacks(iceRestart);
        speechEpoch++;
        changed();
        final CallSignal s = signal;
        signal = null;
        if (s != null) main.postDelayed(s::close, 500);   // lets the hang-up message go first
        release();
        stopService();
        CallRing.cancel(app, call);
        tellRelayEnded();
    }

    /**
     * ChatGPT build-12 review A3: however the call ended (hang-up, lost connection, failed set-up, missed), tell the relay
     * so the chat is free for the next call at once. Its own little thread (the call's workers are shut down by now);
     * tried twice; the relay treats a repeat as fine.
     */
    private void tellRelayEnded() {
        if (!started) return;   // never reached the relay (an unanswered ring is declined by CallRing)
        final String c = chat, id = call;
        Thread t = new Thread(() -> {
            for (int i = 0; i < 2; i++) {
                try {
                    ChatApi.Reply r = ChatApi.post(app, "/v1/chat/call", new JSONObject().put("chat", c).put("call", id).put("act", "end"));
                    if (r.ok() || (r.status >= 400 && r.status < 500)) return;
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "call-end");
        t.setDaemon(true);
        t.start();
    }

    private void release() {
        CallMemory.leave();
        if (partner != null) {
            partner.ended();
            new Diagnostics.Row("call").note("test partner played " + partner.played + " lines, mic buffers " + partner.recordBuffers).log();
        }
        // build 8 (review A5): every step on its own, so one failure (say the camera) can't leave the mic, the speaker
        // mode or the connection behind
        step("speech", () -> {
            if (cutter != null) cutter.drop();
            if (recognizer != null && recListener != null) recognizer.removeCallback(recListener);
            if (recognizer != null) recognizer.setMessagingUse(true);   // after the call the big model unloads after the short idle time
            recWaiting = false;
            phrases.clear();
            lines.clear();   // nothing from the call is kept
        });
        step("read aloud", () -> {
            main.removeCallbacks(readerLoop);
            main.removeCallbacks(voiceAgain);
            if (readCount > 0) new Diagnostics.Row("call").note("read aloud " + (readCount - reader.again()) + ", read again " + reader.again() + ", left out " + reader.dropped()).log();
            reader.setOn(false);
            if (voice != null) voice.close();
            voice = null;
        });
        step("audio", () -> {
            remoteAudio = null;
        });
        step("camera", () -> {
            CameraVideoCapturer cap = capturer;
            capturer = null;
            if (cap != null) {
                try {
                    cap.stopCapture();
                } catch (InterruptedException ignored) {
                }
                cap.dispose();
            }
        });
        step("sinks", () -> {
            localSink.setTarget(null);
            remoteSink.setTarget(null);
        });
        step("channel", () -> {
            DataChannel ch = channel;
            channel = null;
            if (ch != null) {
                ch.unregisterObserver();
                ch.close();
                ch.dispose();
            }
        });
        step("peer", () -> {
            PeerConnection p = pc;
            pc = null;
            videoSender = null;   // disposed with the connection
            if (p != null) {
                p.close();
                p.dispose();
            }
        });
        step("video source", () -> {
            if (videoSource != null) videoSource.dispose();
            videoSource = null;
        });
        step("audio source", () -> {
            if (audioSource != null) audioSource.dispose();
            audioSource = null;
        });
        step("textures", () -> {
            if (textures != null) textures.dispose();
            textures = null;
        });
        step("factory", () -> {
            if (factory != null) factory.dispose();
            factory = null;
        });
        step("audio module", () -> {
            if (adm != null) adm.release();
            adm = null;
        });
        step("egl", () -> {
            if (egl != null) egl.release();
            egl = null;
        });
        if (audio != null) {
            try {
                audio.unregisterAudioDeviceCallback(deviceWatch);
                if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice();
                else //noinspection deprecation
                    audio.setSpeakerphoneOn(oldSpeaker);
                audio.setMode(oldAudioMode);
            } catch (Throwable ignored) {
            }
        }
        work.shutdown();   // lets a queued "cancel ring" go out
        captions.shutdownNow();   // review A3: caption work stops at hang-up (a request already sent may still finish)
        claude.shutdownNow();
    }

    private static void step(String what, Runnable r) {
        try {
            r.run();
        } catch (Throwable e) {
            new Diagnostics.Row("call").note("release " + what + ": " + e.getClass().getSimpleName()).log();
        }
    }

    private void startService() {
        try {
            Intent i = new Intent(app, CallService.class);
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i);
            else app.startService(i);
        } catch (Throwable e) {
            new Diagnostics.Row("call").note("service: " + e.getClass().getSimpleName()).log();
        }
    }

    private void stopService() {
        try {
            app.stopService(new Intent(app, CallService.class));
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------------------------------- build 3: flow

    static final long OVERLAP_MS = CallFlow.OVERLAP_MS;
    static final java.util.Set<String> REACTIONS = CallFlow.REACTIONS;

    static long readMs(String text) {
        return CallFlow.readMs(text);
    }

    /** The reader's-language text of their line (what this screen shows big). */
    private String shownText(Line l) {
        return CallActivity.readerFirst(l, MyLanguage.isMarathi(app))[0];
    }

    /** Their line now shows its translation: after the reading time, tell their phone. */
    private void shown(Line l) {
        String text = shownText(l);
        if (!l.mine) reader.ready(l.id, text, SystemClock.elapsedRealtime());   // mr131: read aloud, when that's on
        main.postDelayed(() -> {
            if (state == State.LIVE && lines.contains(l)) sendData(new JSONObjectBuilder().put("k", "read").put("id", l.id).json);
        }, readMs(text));
    }

    /** One-tap reply to the other person: "ok" (Got it), "again" (Say again), "slow" (Slower). */
    public boolean careful() {
        return careful;
    }

    /** Hard topic was turned on by the other person (their screen says who). */
    public boolean carefulByThem() {
        return careful && carefulByThem;
    }

    /** "🐢 Slow down + careful translation": both phones switch captions to the person's own model; they see Slower. */
    void setCareful(boolean on) {
        if (state != State.LIVE || on == careful) return;
        if (on && !myCloud()) return;   // build 8: Hard topic is Claude on this person's own code
        careful = on;
        carefulByThem = false;
        sendData(new JSONObjectBuilder().put("k", "careful").put("on", on).json);
        if (on) react("slow");
        new Diagnostics.Row("call").note("careful mode " + (on ? "on" : "off")).log();
        changed();
    }

    void react(String r) {
        if (state != State.LIVE || !REACTIONS.contains(r)) return;
        reactionsSent++;
        reactionFromMe = r;
        sendData(new JSONObjectBuilder().put("k", "react").put("r", r).json);
        changed();
    }

    /** The last one-tap reply from them, while it should still show (5 s); "" otherwise. */
    public String reaction() {
        return SystemClock.elapsedRealtime() - reactionAt < 5000 ? reaction : "";
    }

    /** Both are talking at once (or were, a moment ago). */
    public boolean overlapping() {
        return overlapAt > 0 && SystemClock.elapsedRealtime() - overlapAt < 2500;
    }

    private void buzz() {
        buzz(60);
    }

    private void buzz(int ms) {
        try {
            android.os.Vibrator v = (android.os.Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && Build.VERSION.SDK_INT >= 26) v.vibrate(android.os.VibrationEffect.createOneShot(ms, 120));
        } catch (Throwable ignored) {
        }
    }

    static boolean isHeadset(int t) {
        return t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || t == AudioDeviceInfo.TYPE_USB_HEADSET || Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET;
    }

    /** A headset (wired, USB or Bluetooth) is connected. */
    public boolean headset() {
        return headsetDevice() != null || Build.VERSION.SDK_INT < 31 && audio != null && (audio.isWiredHeadsetOn() || audio.isBluetoothScoOn());
    }

    /** The headset the call can use (Android 12+), or null. */
    private AudioDeviceInfo headsetDevice() {
        if (audio == null || Build.VERSION.SDK_INT < 31) return null;
        try {
            for (AudioDeviceInfo d : audio.getAvailableCommunicationDevices()) if (isHeadset(d.getType())) return d;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** The call's sound goes to the headset right now (then their voice can't reach the mic, so it isn't muted while you talk). */
    public boolean soundInHeadset() {
        if (audio == null) return false;
        if (Build.VERSION.SDK_INT >= 31) {
            AudioDeviceInfo d = audio.getCommunicationDevice();
            return d != null && isHeadset(d.getType());
        }
        return !speaker && headset();
    }

    /** Sound to the headset when one is connected (and back to speaker/earpiece when it goes). */
    private final android.media.AudioDeviceCallback deviceWatch = new android.media.AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            main.post(() -> {
                if (state != State.ENDED && headset()) setSpeaker(false);
            });
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            main.post(() -> {
                if (state == State.ENDED) return;
                if (!headset()) setSpeaker(video);
            });
        }
    };

    private android.content.SharedPreferences prefs() {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(app);
    }

    /** "Wait longer before sending" (⋯ menu, this phone): slow or thoughtful speakers get cut less often. */
    public boolean waitLonger() {
        return prefs().getBoolean("callWaitLonger", false);
    }

    void setWaitLonger(boolean on) {
        prefs().edit().putBoolean("callWaitLonger", on).apply();
        if (cutter != null) cutter.setExtraPause(on ? CallCutter.LONGER_MS : 0);
        new Diagnostics.Row("call").note("wait longer " + (on ? "on" : "off")).log();
        changed();
    }

    // ------------------------------------------------------------------------------------------- reading aloud (mr131)

    /**
     * owner 12-26: read aloud goes with hold-to-talk; a switch in the Accessibility
     * menu, off by default, for this phone only. Their translated words are read once they stop talking. While it's on, this
     * person is heard only while they hold the big button. CallReader has the rules.
     */
    public static final String PREF_READ = "callReadAloud";
    private final CallReader reader = new CallReader();
    private CallVoice voice;
    private volatile int voiceState = -1;   // CallVoice.READY and so on; -1 = not started, or starting
    private boolean sampleDue;

    public static boolean readAloudOn(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c).getBoolean(PREF_READ, false);
    }

    public boolean readAloudOn() {
        return readAloudOn(app);
    }

    void setReadAloud(boolean on) {
        prefs().edit().putBoolean(PREF_READ, on).apply();
        new Diagnostics.Row("call").note("read aloud " + (on ? "on" : "off")).log();
        holding = false;
        sampleDue = on;   // one sentence at once, so they know it works and how it sounds
        startReader();
        changed();
    }

    /** The call went live, the switch was tapped, or the person comes back from installing a voice. */
    void startReader() {
        main.removeCallbacks(readerLoop);
        boolean on = readAloudOn() && state == State.LIVE && partner == null;
        reader.setOn(on);
        if (!on || voiceState > CallVoice.READY) {
            if (voice != null) voice.close();
            voice = null;
            voiceState = -1;
        }
        applyMic();
        if (!on) {
            if (captionsNote.equals(voiceNote)) captionsNote = "";
            return;
        }
        if (voice == null) voice = new CallVoice(app, MyLanguage.isMarathi(app), r -> {
            if (state != State.LIVE || !readAloudOn()) return;
            if (r == CallVoice.NO_ENGINE && voiceWorked && voiceRestarts++ < 5) {   // it was here a moment ago: no memory to start it yet
                main.removeCallbacks(voiceAgain);
                main.postDelayed(voiceAgain, 3000);
                return;
            }
            voiceState = r;
            if (r == CallVoice.READY) {
                voiceWorked = true;
                voiceRestarts = 0;
                if (captionsNote.equals(voiceNote)) captionsNote = "";
            } else captionsNote = voiceNote = noVoice(app);   // and the mic works as before
            applyMic();
            changed();
        }, new CallVoice.Lines() {
            public void started(int n) {
                reader.started(n, SystemClock.elapsedRealtime());
            }

            public void done(int n) {
                reader.done(n);
                changed();
            }

            public void failed(int n) {
                if (n == reader.id() && reader.reading()) voiceFailed("the voice app reported a failure");
            }

            public void gone() {
                if (state != State.LIVE || !reader.on()) return;
                if (reader.reading()) voiceFailed("Android stopped the voice app");
                else {
                    new Diagnostics.Row("call").note("read aloud: Android stopped the voice app between lines").log();
                    voiceAgain.run();
                }
            }
        });
        main.post(readerLoop);
    }

    /** mr135: the voice app was there in this call; times it couldn't be started since. */
    private boolean voiceWorked;
    private int voiceRestarts;
    private final Runnable voiceAgain = () -> {
        voiceState = CallVoice.NO_ENGINE;   // startReader() then closes the old connection and makes a new one
        startReader();
    };

    /** The line goes back to the front, and the voice app is started again (Android stops it when memory is short). */
    private void voiceFailed(String why) {
        boolean again = reader.failed(reader.id());
        if (!again) readCount--;
        new Diagnostics.Row("call").note("read aloud: " + why + (again ? ", reading that line again" : ", line given up")).log();
        if (voice != null) voice.silence();
        voiceAgain.run();
        changed();
    }

    private String voiceNote = "";

    static String noVoice(Context c) {
        return MyLanguage.isMarathi(c) ? MyLanguage.pick(c, "", "वाचून दाखवण्यासाठी या फोनवर मराठी आवाज नाही. ⋯ › सुलभता › आवाज मिळवा")
                : MyLanguage.pick(c, "No English voice on this phone for reading aloud. ⋯ › Accessibility › Get the voice", "");
    }

    /** Five times a second while it's on: starts the next line, and gives up on one whose end was never reported. */
    private final Runnable readerLoop = new Runnable() {
        @Override
        public void run() {
            if (state != State.LIVE || !reader.on()) return;
            main.postDelayed(this, 200);
            long now = SystemClock.elapsedRealtime();
            if (reader.overdue(now)) {
                voiceFailed("no end reported");
                return;   // startReader() posted this loop again
            }
            if (voiceState == CallVoice.READY && !reconnecting) {
                if (sampleDue) {
                    sampleDue = false;
                    reader.add(pick("Their words will be read to you like this.", "त्यांचे शब्द असे वाचून दाखवले जातील."), now);
                }
                String text = reader.next(now, theyTalk, holding);
                if (text != null) {
                    readCount++;
                    if (voice == null || !voice.speak(text, reader.id())) {   // the voice app was stopped or updated
                        voiceFailed("the voice app was gone");
                        return;
                    }
                    changed();
                }
            }
        }
    };
    private int readCount;

    /** The phone is reading their words now. */
    public boolean readingNow() {
        return reader.reading();
    }

    /** Back from the page where voices are installed. */
    void recheckVoice() {
        if (voiceState > CallVoice.READY) startReader();
    }

    /** "I want to talk", or "enough": silence at once. */
    void stopReading() {
        if (!reader.reading()) return;
        reader.stop();
        if (voice != null) voice.silence();
        changed();
    }

    private boolean selfMuted;
    private long selfMuteUntil;
    /** mr122: their voice stays off this long after this person stops talking (so a word's tail isn't let through). */
    static final long SELF_MUTE_HANGOVER_MS = 400;

    /** Their voice's level: off while this person talks (mr122), else normal. */
    private void applyVolume() {
        try {
            if (remoteAudio != null) remoteAudio.setVolume(selfMuted ? 0.0 : 1.0);   // WebRTC gain: 1.0 = normal
        } catch (Throwable ignored) {
        }
    }

    /** Build 3: "What did they mean?" A simpler wording in the reader's language from Claude (one request, only when asked). */
    /** "What did they mean?" sends their words and the translation to Claude: only when they allow it (build 8, A1). */
    public boolean meaningAllowed(Line l) {
        return l != null && (l.mine ? myCloud() : theirWordsToClaude());
    }

    void meaning(Line l, java.util.function.Consumer<String> done) {
        if (l == null) return;
        if (!meaningAllowed(l)) {
            done.accept(null);
            return;
        }
        final String said = l.said, tr = l.translated, me = Me.asSender(app), them = peerName;
        final boolean fromMarathi = l.marathi, readerMarathi = MyLanguage.isMarathi(app);
        try {
            claude.execute(() -> {
                String m = ClaudeTranslator.callMeaning(app, said, tr, fromMarathi, readerMarathi, them, me);
                new Diagnostics.Row("call").note("what did they mean: " + (m == null ? "failed" : "ok")).log();
                main.post(() -> done.accept(m));
            });
        } catch (Throwable e) {
            done.accept(null);
        }
    }

    /** Which way the call's media goes (direct, through a STUN-found address, or through the TURN relay): logs only. */
    // ChatGPT build-9 review 4.2: count remote candidates WebRTC refused (logged with the ice rows)
    private int candidatesRejected;

    private void added(boolean ok) {
        if (!ok) {
            candidatesRejected++;
            count(remoteKinds, "REJECTED");
        }
    }

    /** review 4.4: a missing stat is "replies ?", never counted as a reply. */
    static String replies(Object n) {
        if (n == null) return " replies ?";
        return "0".equals(String.valueOf(n)) ? " no-replies" : " got-replies";
    }

    /** build 9: candidate-pair states by local/remote kind, logged once when a call fails before going live. */
    private void failedPairs(Runnable then) {
        final PeerConnection p = pc;
        final boolean[] done = {false};
        Runnable finish = () -> {
            if (done[0]) return;
            done[0] = true;
            then.run();
        };
        main.postDelayed(finish, 2000);
        if (p == null) {
            finish.run();
            return;
        }
        try {
            p.getStats(report -> {
                java.util.TreeMap<String, Integer> pairs = new java.util.TreeMap<>();
                try {
                    java.util.Map<String, RTCStats> m = report.getStatsMap();
                    for (RTCStats st : m.values()) {
                        if (!"candidate-pair".equals(st.getType())) continue;
                        RTCStats l = m.get(String.valueOf(st.getMembers().get("localCandidateId")));
                        RTCStats r = m.get(String.valueOf(st.getMembers().get("remoteCandidateId")));
                        String k = (l == null ? "?" : l.getMembers().get("candidateType") + "/" + l.getMembers().get("protocol"))
                                + ">" + (r == null ? "?" : r.getMembers().get("candidateType"))
                                + " " + st.getMembers().get("state")
                                + replies(st.getMembers().get("responsesReceived"));
                        count(pairs, k);
                    }
                } catch (Throwable ignored) {
                }
                new Diagnostics.Row("call").note("ice failed pairs " + pairs).log();
                main.post(finish);
            });
        } catch (Throwable e) {
            main.post(finish);
        }
    }

    private void logRoute() {
        if (pc == null || state != State.LIVE) return;
        pc.getStats(report -> {
            String r = "?";
            try {
                java.util.Map<String, RTCStats> m = report.getStatsMap();
                for (RTCStats st : m.values()) {
                    if (!"candidate-pair".equals(st.getType())) continue;
                    Object nom = st.getMembers().get("nominated"), ok = st.getMembers().get("state");
                    if (!Boolean.TRUE.equals(nom) || !"succeeded".equals(String.valueOf(ok))) continue;
                    RTCStats local = m.get(String.valueOf(st.getMembers().get("localCandidateId")));
                    RTCStats remote = m.get(String.valueOf(st.getMembers().get("remoteCandidateId")));
                    r = (local == null ? "?" : String.valueOf(local.getMembers().get("candidateType"))) + "/"
                            + (remote == null ? "?" : String.valueOf(remote.getMembers().get("candidateType")));
                    Object rtt = st.getMembers().get("currentRoundTripTime");
                    if (rtt instanceof Double) r += " rtt " + Math.round((Double) rtt * 1000) + " ms";
                    break;
                }
            } catch (Throwable ignored) {
            }
            final String fr = r;
            main.post(() -> {
                route = fr;
                new Diagnostics.Row("call").note("route " + fr + " (relay = through TURN; host/srflx = direct)").log();
            });
        });
    }

    // ------------------------------------------------------------------------------------------- for the screen

    void listen(Runnable r) {
        listener = r;
    }

    /**
     * Review 12-19: a call screen that closes lets go of the call only if it still holds it (a newer screen for the
     * same call may have taken over).
     */
    void detach(Runnable r, VideoSink local, VideoSink remote) {
        if (listener == r) listener = null;
        localSink.clearIf(local);
        remoteSink.clearIf(remote);
    }

    private void changed() {
        Runnable r = listener;
        if (r != null) r.run();
    }

    public State state() {
        return state;
    }

    public String endReason() {
        return endReason;
    }

    public boolean video() {
        return video;
    }

    boolean started() {
        return started;
    }

    /** Their video is coming in and their camera is on. */
    public boolean showTheirVideo() {
        return remoteVideo && !theirCameraOff;
    }

    public boolean muted() {
        return muted && !(talkOnly() && micAllowed);   // the button decides then; the mute is back when reading is off
    }

    /** My camera is off: by my own choice, or paused by low service mode (pictureOff). */
    public boolean cameraOff() {
        return cameraOff || pictureOff;
    }

    public boolean speaker() {
        return speaker;
    }

    public boolean holdMode() {
        return holdMode;
    }

    public boolean holding() {
        return holding;
    }

    public boolean frontCamera() {
        return frontCamera;
    }

    public boolean meMarathi() {
        return meMarathi;
    }

    public boolean theyTalk() {
        return theyTalk;
    }

    public boolean reconnecting() {
        return reconnecting;
    }

    public long theirLastLineAt() {
        return theirLastLineAt;
    }

    public String note() {
        if (!captionsNote.isEmpty()) return captionsNote;
        if (state == State.LIVE && tooSmall) return pick("This device has too little memory to write down what you say. You still see what they say.",
                "या फोनमध्ये मेमरी कमी आहे, त्यामुळे तुमचे बोलणे लिहिले जात नाही. त्यांचे बोलणे तुम्हाला दिसेल.");
        if (state == State.LIVE && theyTooSmall) return pick("Their device can't write down what they say. They still see what you say.",
                "त्यांच्या फोनवर त्यांचे बोलणे लिहिले जात नाही. तुमचे बोलणे त्यांना दिसेल.");
        return speakHint();
    }

    public long liveSince() {
        return liveSince;
    }

    /** Milliseconds of the phrase this person is saying now (the talk bar). */
    public int talkMs() {
        return cutter == null || !captionsWanted() ? 0 : cutter.talkMs();
    }

    public List<Line> lines() {
        return lines;
    }

    EglBase.Context eglContext() {
        return egl == null ? null : egl.getEglBaseContext();
    }

    void showLocal(VideoSink s) {
        localSink.setTarget(s);
    }

    void showRemote(VideoSink s) {
        remoteSink.setTarget(s);
    }

    private String pick(String en, String mr) {
        return MyLanguage.pick(app, en, mr);
    }

    /** A video sink the screen can attach to and detach from while the call goes on. */
    static final class ProxySink implements VideoSink {
        private volatile VideoSink target;

        void setTarget(VideoSink t) {
            target = t;
        }

        synchronized void clearIf(VideoSink t) {
            if (target == t) target = null;
        }

        @Override
        public void onFrame(VideoFrame f) {
            VideoSink t = target;
            if (t != null) t.onFrame(f);
        }
    }

    private class Sdp implements SdpObserver {   // build 8: not static, so a failure can end the call
        private final String what;

        Sdp(String what) {
            this.what = what;
        }

        public void onCreateSuccess(SessionDescription d) {
        }

        public void onSetSuccess() {
        }

        public void onCreateFailure(String e) {
            sdpFailed(what);
        }

        public void onSetFailure(String e) {
            sdpFailed(what);
        }
    }

    /** JSONObject.put without the checked exception. */
    static final class JSONObjectBuilder {
        final JSONObject json = new JSONObject();

        JSONObjectBuilder put(String k, Object v) {
            try {
                json.put(k, v);
            } catch (Exception ignored) {
            }
            return this;
        }
    }
}
