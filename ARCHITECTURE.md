# GenieV2 Android architecture

Genie should help a user navigate another app by voice, let someone follow a movie through captions or adapted speech, and answer a later question using what the user actually saw or heard. The session is the common boundary for capture consent, source attribution, retrieval, and erasure.

## Native screen guidance and control

The service takes a bounded snapshot of the active application window for an explicit guide request or for screen recall during a live session. It reads visible text, a pane title or heading, labeled controls, and capture time. It skips field values and rejects snapshots containing a visible password, a sensitive node, or a recognized English credential label such as “verification code.” A code presented without an identifiable cue can evade this filter. Apps vary in the accessibility information they expose.

The accessibility service hosts a floating Genie button. A microphone foreground service runs Vosk to detect “Gemma” on the device. After activation, Gemini Live handles microphone input, tool selection, and spoken responses. Audio playback drains before the microphone reopens for follow-up speech. Ending the conversation, locking the screen, or disconnecting the service closes the session. The floating button can also start a screen description without microphone input. [Android accessibility services](https://developer.android.com/guide/topics/ui/accessibility/service) · [Gemini Live audio](https://firebase.google.com/docs/ai-logic/live-api/capabilities)

Gemini Live calls tools for screen reading, app launching, navigation, Recall, and Live Subtitles. Android validates control IDs against fresh accessibility nodes before acting. Recall searches the local index and sends a small set of redacted evidence. The subtitles tool uses the existing media playback capture service after Android grants consent. [Firebase function calling](https://firebase.google.com/docs/ai-logic/function-calling)

## Live media and hybrid inference

The media source is an explicitly authorized Android MediaProjection foreground service with AudioPlaybackCapture and AudioRecord. It uses 16 kHz mono PCM and discards consumed buffers. The original transcript is the sole media evidence sent to local recall. Adapted playback uses AudioTrack at 24 kHz. The caption overlay is nonfocusable and nontouchable. It can show the original transcript, the adapted transcript, or both. Android permits capture only for eligible media. In other apps the adapted track has independent playback. [Android playback capture](https://developer.android.com/media/platform/av-capture)

| User choice | Processing and output | Acceptance check |
| --- | --- | --- |
| Private captions | The bundled Vosk English model streams interim text into the overlay and sends finalized segments to recall. | With networking disabled, measure first-caption latency, finalization delay, and word errors. Corrections update the existing caption. |
| Private translation and spoken captions | Final English captions feed ML Kit's on-device translation models. Android TextToSpeech uses an installed offline voice for the requested language. The queue allows two outstanding utterances to limit playback delay. | Download models and a voice, disable networking, then verify translated text and spoken output from eligible English media. |
| Cloud captions or translated speech | Separate opt-in precedes capture. A Firebase callable function protected by App Check issues constrained, single-use tokens for the dedicated Gemini Transcribe Live and Live Translate models. The Android client streams directly to Gemini. It renews dedicated sessions before token expiry and retries transient interruptions with bounded backoff. The same capture consent applies until the user or Android stops it. Audio played during reconnection can be missed. | Demonstrate a real cloud stream on device. Check timing, translation fidelity, names, numbers, intelligibility, reconnect, stop, and revocation. |
| Same-language adapted speech | Firebase AI Logic uses Gemini Live native audio with a media rendition instruction. Audio and response transcripts are streamed. | Check faithful rendition, pace, interruption handling, and overlap with the original player. |
| Private screen recall | Firebase AI Logic uses ONLY_ON_DEVICE with the Nano preview category for private evidence. Local retrieval still supplies source excerpts when inference is unavailable. | Ask a private question offline on a supported phone and verify the source. Repeat on an unsupported device using local retrieval. |
| Generic screen guidance | PREFER_ON_DEVICE can fall back to cloud Gemini using control counts and scrolling capability. Apply private app and action labels locally. | Verify the SDK-reported inference source on both paths and inspect the allowed payload fields. |

The pinned Firebase Android SDK exposes realtime audio input and input/output transcription. Dedicated translation uses the separate Gemini Developer API transport to supply target-language configuration. The Firebase SDK continues to supply Nano, cloud hints, and general native audio. Foreground-only Nano inference runs from user-triggered work in Genie. [Firebase Live configuration](https://firebase.google.com/docs/ai-logic/live-api/configuration) · [Dedicated translation API](https://ai.google.dev/gemini-api/docs/live-api/live-translate) · [Firebase hybrid capabilities](https://firebase.google.com/docs/ai-logic/hybrid/android/get-started)

## Evidence, vectors, and temporal graph

1. The app keeps the latest 30 screen snapshots and 90 finalized media segments in memory. With private history enabled, each compressed observation also has a SQLite row with session ID, source app or stream ID, capture time, and optional media offset. AES-GCM protects the evidence, vectors, and recaps with a key held by Android Keystore.
2. Apply local redaction rules before embedding. The bundled MediaPipe Universal Sentence Encoder produces 100-dimensional vectors. The database stores embeddings alongside encrypted evidence and uses exact cosine ranking over a bounded history. Keyword matches preserve support for names and exact quotations. [MediaPipe Text Embedder](https://developers.google.com/edge/mediapipe/solutions/text/text_embedder)
3. Build a temporal graph from the retained evidence at query time. Event nodes connect to venue and start-time claims. Every edge points to its source and observation time. Generic event names are scoped to their source, while explicit event names can link across apps. The latest matching claim and earlier distinct claims can be presented to Nano with their sources and capture times.
4. Use a single background dispatcher for vault mutations. Erasure invalidates the session and persists deletion intent before cleanup. Compaction and pruning update evidence and recaps in a transaction.

## Daily text recap, PII, and retention

History is opt-in. The vault groups captures into 24-hour UTC days. It deduplicates repeated passages and compacts completed days into a redactable recap grouped by source and a bounded set of supporting excerpts. Graph claims are reconstructed from those excerpts. Raw media audio stays in transient buffers.

Local patterns cover common phone, email, URL, address, and account-number formats. Recognized credential labels are excluded at ingestion. Recaps use consistent speaker aliases within a draft. Where Firebase on-device inference is available, the user can run an additional contextual privacy check. A final pattern scan and editable preview precede export through Android's document picker. Detection is best effort and requires review for unrecognized personal details.

Commit the recap and retained evidence before deleting the remaining rows and vectors. One recap per session and day makes repeat jobs idempotent. History expires in up to seven days. The app applies expiry at retrieval time, and a persisted Android JobScheduler job handles eventual disk cleanup. Exported documents are controlled by their destination.

## Delivery and device checks

1. **Voice navigation.** Ask Genie to inspect a live screen, activate one named control, and go back. Check stale targets, duplicate controls, lock, rotation, service disable, large fonts, and interaction with the IME. Verify spoken selection and audio feedback on device.
2. **Private recall and daily history.** Test a paraphrased venue question after switching apps, a later venue correction, expiry while offline, and erase during indexing.
3. **Live captions and adaptive audio.** Test simultaneous Genie speech, media transitions, end-of-stream, and stopping capture mid-utterance. Connect the Firebase project and deploy the callable broker before live cloud verification.
4. **Hackathon verification.** Record actual on-device and cloud inference with App Check, document hardware and model availability, and demonstrate the working paths with nonprivate content. Publish only with the team's authorization.
