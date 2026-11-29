# GenieV2 for Android

Genie helps Android users navigate apps by voice, follow eligible media through captions or adapted speech, and recall something they saw or heard earlier. The app runs on Android 11 or newer.

Use **Home** to start a session, **Recall** to ask a question, **Live** for media, and **Recaps** for saved and exportable history. Genie uses Material 3 with system light and dark themes. The audio meter reflects captured playback levels, and the Home illustration moves while a session is active.

## Try session recall

Open **Genie Recall → Try a sample session → Ask Genie**. The sample moves from a message to a calendar. Asking “Where did Tunde say the event was?” retrieves “Tunde: The event is at the main auditorium.” The sample runs without enabling accessibility access or configuring a Firebase account.

On Android 12 and newer, **Speak a question** appears when Android provides an on-device speech recognizer. Grant microphone access, dictate, review the question, and tap **Ask Genie**.

For screen recall, choose **Enable screen guide**, enable Genie Recall in Android Accessibility, return to Genie, and tap **Start a session** on Home or Recall. Read some text in another app, switch apps, and return to Recall to ask about it. **End session and erase** clears its memory and saved derivatives. With private history enabled, **End session and keep private history** keeps source excerpts for recall and recaps.

On **Live**, choose private or Gemini media and approve Android's playback-capture prompt. Private media uses the bundled English speech model. Use ML Kit language packs to translate English captions locally, and install an offline Android voice if you want Genie to speak the original or translated captions. Gemini modes send eligible playback audio to Google during capture and renew the connection during longer captures. Start playback in the other app. The accessibility service can display captions over the other app, and the foreground service exposes a stop action. Adapted speech plays separately from the original media. **Also remember screens** in Recall adds screen capture to an active media session and keeps its transcript.

Under **Daily recaps**, turn on private history to retain encrypted evidence and recaps for up to seven days. Review and edit a redacted recap before using **Export text**. A recap can still contain details that require manual review. The date shown is the UTC date of capture.

## Use the spoken screen guide

1. Turn on Genie Recall under Android Accessibility. Genie plays its welcome once per activation. The floating Genie button and **Hear this screen** start a spoken screen description.
2. Grant microphone access when prompted and say “Gemma.” The wake word runs on the device. Gemini Live hears and answers aloud during the active conversation. It waits for spoken output to finish before reopening the microphone.
3. Try “What’s on this screen?”, “Open WhatsApp,” “What did I see about the meetup?”, or “Start live subtitles.” Android asks you to approve media capture. Say “Go to sleep” to end the conversation or “Stop listening” to turn off the wake word.

The spoken assistant uses Gemini Live via Firebase AI Logic. Recall searches the device’s evidence index and returns a small set of filtered results for answers about the past. Screen Recall can be started by voice. The accessibility shortcut requests a spoken screen description without opening the microphone.

Genie reads the current controls, takes one action, and checks the result before continuing. For a message, it opens the chat, focuses the editor, types the draft, then reads back the recipient and draft for confirmation before pressing Send. To check the screenshot path, enable **Visual screen assistance**, ask Genie to take a screenshot, then open **View last annotated screenshot** in Screen guide settings.

Genie can also swipe in four directions, scroll, double-tap, press and hold, drag between visible controls, and pinch to zoom in or out in apps that support those gestures.

## Build and enable hybrid AI

Open this directory in Android Studio, or use JDK 17 and Android SDK 36 to run the following from PowerShell.

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:installDebug
```

1. Register the Android app `com.akimy.geniev2` in your Firebase project. Complete Firebase AI Logic setup with the Gemini Developer API backend. Place the project's downloaded `google-services.json` in `app/` and rebuild.
2. Enable App Check enforcement for Firebase AI Logic. For local testing, trigger **Describe last screen** using a debug build and register the debug provider token from local Logcat in Firebase App Check. The release build uses Play Integrity, which requires registering the release app and its signing certificate in App Check. Keep debug tokens private. [Firebase setup guide](https://firebase.google.com/docs/ai-logic/hybrid/android/get-started?api=dev)
3. For on-device Recall testing, use a supported Android phone with the AICore preview requirements fulfilled. Open **Genie settings** and check Nano Fast or Nano Full. Android determines model availability. [On-device model options](https://firebase.google.com/docs/ai-logic/hybrid/android/configuration-options)
4. With Firebase configured, use **Describe last screen** on a supported phone and then on a phone without the preview model. Read the inference source below the answer. A failed or unavailable AI call produces a labeled local result. The sample and local search also work in a build without Firebase configuration.

### Configure dedicated Gemini Live

The Firebase Android SDK supplies native-audio adaptation and a cloud-caption path. The dedicated Gemini Transcribe Live and Live Translate models use the callable token broker under `functions/`. In the same Firebase project, create a Firestore database for the broker's rate limit, set the `GENIE_GEMINI_API_KEY` Functions secret, and deploy `genieLiveToken`. The Gemini API key stays in the server secret. The callable broker checks App Check and sends clients short-lived, single-use Live tokens. Leave client Firestore access to the broker's internal `_genieLive` collection denied.

```powershell
firebase functions:secrets:set GENIE_GEMINI_API_KEY
firebase deploy --only functions:genieLiveToken
.\gradlew.bat :app:assembleDebug -PgenieLiveTokenUrl=https://YOUR_DEPLOYED_CALLABLE_URL
```

The build property is a public HTTPS endpoint. Keep the API key out of Gradle and Android configuration. Model availability, App Check, and the broker connection require end-to-end verification with the configured project. [Dedicated Live Translate](https://aistudio.google.com/docs/live-api/live-translate) · [App Check for callable functions](https://firebase.google.com/docs/app-check/cloud-functions)

## What each feature can access

| Feature | Inputs and behavior |
| --- | --- |
| Screen memory | Recent snapshots and finalized transcript segments remain in process memory during a session. Private history adds an AES-GCM encrypted SQLite database. The service excludes editable fields and rejects screens with recognized credentials or platform sensitivity markers. |
| Spoken screen guide | Vosk processes the wake word on the device. Gemini Live receives audio during the conversation and calls Android navigation, Recall, and Live Subtitles tools. Screen actions are checked against the current accessibility tree. |
| Ask Genie | Local sentence embeddings, keyword retrieval, and a temporal graph retrieve evidence. The graph covers event venues and start times. Firebase AI Logic uses `ONLY_ON_DEVICE` to select a matching passage when available. The UI shows the source, capture time, and approximate capture offset for media evidence. |
| Describe last screen | The Firebase AI Logic `PREFER_ON_DEVICE` request contains a fixed instruction, control counts, and scrolling availability. Cloud fallback uses `gemini-3.5-flash-lite`. App identity and action labels are joined to the response on the phone. |
| Sample session | Two fictional snapshots exercise the same recall and description code as live capture. The sample can be screen-recorded for a walkthrough. |

GenieV2 reuses the original Genie's Gradle wrapper and launcher artwork, and adapts its accessibility-tree traversal. Its session memory, capture service, Compose interface, and Firebase routing are new. The original project lives under `Genie/` and builds independently.

## Architecture and device testing

The [architecture and delivery plan](ARCHITECTURE.md) covers voice navigation, hybrid AI routing, media capture, vector and graph retrieval, PII redaction, daily recaps, and expiry.

For the spoken guide, check the floating Genie button and the Gemma wake flow. Check the microphone waveform, a spoken app launch, a question answered from Recall, and starting and stopping subtitles after Android grants capture permission.

Run the native instrumentation suite with a connected, unlocked test phone. It opens a test window, inspects real accessibility nodes, and checks heading detection, one-click activation, changed targets, and password suppression. Existing accessibility services can continue running during the test.

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest
```
