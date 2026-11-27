# Live Translator for Android

English subtitles, in a floating box over TikTok, for Ukrainian TikTok LIVE streams (other languages selectable).
Download **[LiveTranslator.apk](LiveTranslator.apk)** on the phone and install it (allow "install unknown apps" when asked).
Android 10+; the best mode needs Android 13+.

How it works
- **TikTok sound directly** (Android 13+): Android's screen-capture permission lets the app hear other apps' sound
  (AudioPlaybackCapture). The sound goes into the phone's speech recognizer (Google), each sentence is translated
  with Google Translate, and the result is shown in a draggable overlay. Nothing is recorded or saved except the text transcript.
- **Microphone**: the recognizer listens through the mic while TikTok plays out loud. Use it if TikTok blocks direct
  capture on your phone (the overlay says "No sound is reaching the app").
- Transcript (original + translation) can be shared from the app.

Build (no Android SDK needed; tools come from Maven Central, see `build.sh`):

    TOOLS=<tools dir> KEYSTORE=livetranslator.p12 KEYPASS=<password> ./build.sh

Updates must be signed with the same keystore, or Android refuses to install them over the old app.
Bump `VERSION_CODE` for each update.
