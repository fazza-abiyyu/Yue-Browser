# Media & Playback Controls

Yue Browser features custom media hooks that provide desktop-grade background playback and interactive video controls.

---

## 1. Background Playback

- **Behavior**: Audio and video continue playing in the background — even when locking the phone, turning off the screen, or using other apps.
- **Tab switching**: When background play is enabled (Normal/Private setting), switching to another existing tab keeps the playing tab alive (rendered offscreen, not paused on tab hide).
- **Tab switcher**: When background play is disabled, opening the tab switcher pauses the active tab and resumes it when you return. When background play is enabled, media keeps playing while the tab switcher is open.
- **Implementation**: Intercepts `navigator.mediaSession` calls and binds them to Android `MediaSession` and notification bar controllers. Supports play, pause, seek, and track-skipping actions globally.

**Key Sources:**

- [`MediaSessionManager.kt`](../app/src/main/java/com/yue/browser/data/engine/MediaSessionManager.kt) — Bridges WebView media hooks to Android `MediaSession`.
- [`SystemWebViewMediaSessionInterface.kt`](../app/src/main/java/com/yue/browser/data/engine/SystemWebViewMediaSessionInterface.kt) — JS interface used by injected scripts.
- [`SystemWebViewSession.kt`](../app/src/main/java/com/yue/browser/data/engine/SystemWebViewSession.kt) — Handles tab hide/show pause-resume behavior.
- [`MainBrowserWebsitesLayout.kt`](../app/src/main/java/com/yue/browser/presentation/ui/components/MainBrowserWebsitesLayout.kt) — Keeps background media tab rendered offscreen.
- [`MainBrowserScreen.kt`](../app/src/main/java/com/yue/browser/presentation/ui/MainBrowserScreen.kt) — Pauses/resumes active tab when opening/closing the tab switcher (when background play is disabled).
- [`PlaybackSettingsScreen.kt`](../app/src/main/java/com/yue/browser/presentation/ui/PlaybackSettingsScreen.kt) — Playback-related user preferences.

## 2. Video Controls & Speedup Gesture

- **Hold to Speedup**: Long-pressing inside a playing video instantly speeds up playback to **2x**. Releasing restores the normal playback rate immediately.
- **Fullscreen Auto-Rotation**: Forces the device layout to landscape when videos enter fullscreen, and reverts to portrait on exit.

**Key Sources:**

- [`WebViewScriptsVideo.kt`](../app/src/main/java/com/yue/browser/data/engine/WebViewScriptsVideo.kt) — Video control and speed-up JavaScript injections.

## 3. Long-Press Media/Link Menu

- **Images/Links**: Long-press shows actions such as open, copy, download, and share (context-dependent).
- **Videos**: Long-press on a playing video is reserved for the hold-to-speedup gesture.

**Key Sources:**

- [`LongPressMediaMenu.kt`](../app/src/main/java/com/yue/browser/data/engine/LongPressMediaMenu.kt) — Detects long-press targets and exposes menu actions.
