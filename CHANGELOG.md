# Changelog

All notable changes to this project will be documented in this file.

## \[1.1.14] - 2026-12-09

### ✨ New Features

- **Adblock Filtering Profiles**: Pick a remote policy profile on the Adblock Filters screen — Balanced, Aggressive, Minimal, Anti-Judol, or Streaming. The choice is persisted, restored on startup before sync, and drives which filter strategy the engine applies.

- **Long-Press Menu for Images & Links**: Brave-style native popup on long-press (open in new tab, copy link, download, share) detected via hit-test results. `<video>` is deliberately excluded so hold-to-speedup keeps working, and text selection is untouched for other content.

- **History Date Filters**: Filter chips for All / Today / 7 days / 30 days on the History screen.

- **In-Page (Blob) Downloads**: Files generated inside the page itself — converter/PDF tools that build a `blob:` (or `data:`) URL and trigger `a[download]` or `window.open` — now actually download: contents are read in-page and written to disk, including blob popups opened via `window.open`.

### 🎨 Improvements

- **Tab Count Alignment**: The tab-count number in the tab switcher header and the bottom-bar tab chip are now optically centered (font padding trimmed, legacy -2.5dp / -2px nudges removed), so they sit dead-center in their boxes across fonts.

- **Download Filenames**: Extensions are now resolved from `Content-Disposition` before MIME type, and header probing falls back to a ranged GET when HEAD is rejected — far fewer downloads landing as `.bin`.

- **Fullscreen Lock Button**: The orientation-lock overlay button now stays visible for 3.5 seconds (was 2) after entering fullscreen or being tapped, reappears whenever the device rotation changes during fullscreen, and hides immediately on double-tap — single tap brings it back.

### 🐛 Bug Fixes

- **Pages Rendering Without CSS**: Stylesheet requests now bypass adblock blocking, with a one-time retry 2.5s after page finish, so sites that previously loaded unstyled recover their styling.

- **History Junk Entries**: `data:`, `about:`, `blob:`, `javascript:`, `chrome-error:` and `yue://` URLs are never recorded; entries without a recognizable title are dropped, missing titles are backfilled from the loaded page, titles are no longer cut off, and history is capped at 3000 entries.

- **Unresponsive Download Buttons**: The click-capture ad filter no longer swallows clicks on download links (`download` attribute, file extension in the path, or a filename in query parameters), and script-popup navigation blocking now recognizes download URLs that carry the filename in query parameters (`?file=app.apk`) instead of killing the download.

- **Downloads Stuck Forever**: Stale `DOWNLOADING`/`PENDING` entries left behind by a killed app are reset to paused on startup and resume on re-click instead of being silently ignored; fresh downloads truncate stale partial files instead of resuming on top of unrelated leftovers.

- **Corrupt / Truncated Downloads**: Chunk downloads now require a real `206 Partial Content` when a range offset is requested, writes are capped at chunk boundaries, and any short read (server dropping early, ignoring `Range`) fails the download instead of marking a half-written file — e.g. a broken APK — as completed.

- **Fullscreen Orientation Lock Carrying Over**: Locking rotation during a landscape video used to force every later fullscreen session into landscape, so portrait videos rotated sideways or refused to enter fullscreen properly. A remembered lock now applies to the orientation the device is actually in when fullscreen starts — the same behavior as the in-fullscreen lock button.

### 🔧 Internal

- **AdBlockManager Split**: The monolithic `AdBlockManager` (deleted) is replaced by `AdBlockEngine` plus dedicated blocking/cosmetic/redirect services, with remotely-synced rule files (`RuleFiles`) preferred over bundled assets and the strategy API moved to `https://yue.v-va.cc`.

- History date-filter, adblock-profile, and long-press menu strings added in English and Indonesian.

- versionCode 21 / versionName 1.1.14.

## \[1.1.13] - 2026-11-08

### ✨ New Features

- **Customizable Drawer Menu**: Reorder menu entries with drag-and-drop, pick grid presets from 5×2 to 5×4, hide unused items, and open Site Settings directly from the drawer.

- **Home Shortcut Controls**: Toggle shortcut tiles, add tiles without labels, set shortcut fill/limit, and switch search engines from an anchored quick-switch popup on the new-tab page.

- **Slimmer Browser Bar & Navigation**: Bars reduced to 48dp with a forward button, back-to-home shortcut, undo-close-tab, and the FAB removed — more room for content.

- **Search Engine Selector in Overlay**: Choose between registered engines directly in the search overlay, with private-red engine icons in incognito.

- **Scanner Upgrades**: Pinch-to-zoom, torch toggle, scanning from a saved file, and custom line icons across the QR/barcode scanner.

- **Settings Layout Refresh**: Shortcut toggles with max-value slider, rounded step markers, and a 720dp wide layout for tablets.

- **Design Token Foundation**: Introduced `YueColors` / `YueShapes` / `YueTypography` / `YueDimens`, added bright `surfaceContainer` slots, and swept hardcoded colors across the tab switcher, translate bars, undo banner, downloads, lock screens, welcome page, and site settings.

### 🎨 Improvements

- **Incognito Navbar Consistency**: Incognito bars now share the same surface, pill, and text colo rs as normal mode, while back/forward/menu icons and engine icons keep the red private accent.

- **Anchored Engine Menu**: The engine quick-switch menu now opens directly under its icon and uses neutral hover/ripple instead of a red tint.

- **Dialog Borders**: Thin gray outline added to the WebLock PIN modal and the SSL certificate details dialog, matching the Site Settings dialog.

### 🐛 Bug Fixes

- **WebLock PIN Race**: PIN verification fired at four digits even though stored PINs are always six, causing false mismatches and step resets. Verification now runs only on the sixth digit.

- **Close All Wiped Incognito Session**: Closing all tabs now removes only normal tabs; private tabs stay open and the switcher remains in the private grid after unlock.

- **Popup Protection**: Fixed truth-check untagging, added a `data:` URL fallback, and resumed the replacement tab when a popup closes.

- **Undo Close-Tab Timer**: Undo close-tab no longer depends on a 4-second timer.

### 🔧 Internal

- Scanner, offline, and site-permission strings extracted for English and Indonesian, plus the Apache license label.

- versionCode 20 / versionName 1.1.13; landing page metadata updated to 1.1.13.

- `scripts/start-emulator.sh` now defaults to the `Medium_Phone` AVD.

## \[1.1.12] - 2026-11-06

### ✨ New Features

- **Native Element Picker Toolbar**: The picker toolbar is now a native Compose dock stacked directly above the browser bottom bar (same width and alignment), so HTML ad overlays can no longer cover it. Includes item count, HOLD/BULK mode toggle, Clear, Delete, and Close actions.

- **HOLD & BULK Picker Modes**: HOLD lets the page scroll while picking (tap to select), BULK blocks scrolling for rapid multi-select. Mode state is synchronized between the native toolbar and the JS picker.

- **Persistent Element Blocking**: CSS selectors picked with "Block element" are saved per domain and automatically re-applied as user cosmetic CSS on later visits, instead of only hiding the element for the current session.

- **Private Picker Domains**: Selectors picked from an incognito tab are stored as private — the domain and selector are masked in the Blocked Elements list until unlocked with biometrics/PIN.

- **Lazy Remote Filter List**: The blocklistproject ads list is downloaded in the background with a 24-hour disk cache. Fresh cache loads from disk only, and download failures silently fall back to bundled filters — startup is never blocked.

### ⚡ Performance

- **Judol Keyword Caching**: Gambling keyword assets and per-host detection results are cached instead of re-reading and re-parsing the asset files on every WebView request, removing per-request disk I/O that made script-heavy sites feel slow.

- **Picker Overlay Refresh**: Selection overlays are now repositioned via a throttled scroll/resize listener, so selections stay accurate while scrolling without generating hundreds of layout reads per gesture.

### 🐛 Bug Fixes

- **HOLD Mode Locked Page Scrolling**: `getPointElement()` now preserves the overlay's original `pointer-events` value instead of always restoring `auto`, so a touch in HOLD mode no longer re-arms the overlay and freezes page scrolling.

- **Picker Stuck in Selection Mode**: Closing the picker now calls the internal JS `stop()` to remove all document-level listeners, and the native toolbar auto-closes when the page reloads — no more zombie toolbar or taps still selecting elements after dismissal.

- **Picker Delete Doing Nothing**: Selector generation is guarded per element, so one detached element no longer aborts the whole submit and leaves the Delete button unresponsive.

- **Ad Overlays Covering the Picker**: Migrated the picker toolbar out of HTML into native Compose, eliminating the z-index race where late-injected ad overlays rendered above the picker.

- **Shortener "Please Wait" Pages**: Redirect targets hidden in query params (plain or base64) and URL fragments are now decoded and evaluated before blocking, and direct navigation to the real destination also applies to same-tab navigation — not only popups. Popups are judged by their actual destination instead of the shortener host.

- **Video Playback Broken by Ad Blocking**: Removed generic query parameters (`ref=`, `aff=`, `clickid=`, `utm_source=`) from the path keyword list, since that check runs on every subresource and was blocking video/CDN/poster requests.

### 🔧 Internal

- Added `adsterra.net` / `adsterra.org`, `popmyads.com`, `osarcotypes.com`, `kykay.com`, `sopidandro.com`, and `popunder.net` to the bundled domain list and native intercept lists.

- Path keyword blocks now log the matched reason for easier ad-block debugging.

- Picker strings and item-count plurals added for English and Indonesian.

- versionCode 18 → 19; landing page version metadata updated to 1.1.12.

## \[1.1.11] - 2026-11-01

### ⚡ Performance

- **Faster App Open / First Tab**: Ad-block filter parsing (50,000+ rules) moved off the main thread and now runs only once with a re-initialization guard — previously it re-parsed synchronously on the UI thread for every WebView session, causing multi-second startup jank.

- **Smooth Tab Creation & Switching**: Tab thumbnails are now captured asynchronously via GPU-side `PixelCopy` (previously a full-page software render stalled the main thread for seconds when opening the tab switcher — 168 dropped frames → 0). Tab state marshalling, disk writes, and cached thumbnail/favicon decoding all moved off the main thread; autosave is debounced so rapid tab operations coalesce into one save.

- **No More Blank-While-Scrolling on Script-Heavy Pages**: Cosmetic ad-block scripts are debounced and periodic full-DOM rescans now start only after the page finishes loading, so they no longer compete with hydration and lazy rendering. Content now appears roughly 2× faster on client-side-rendered pages.

### 🐛 Bug Fixes

- **Comments Disappearing on Forum/Comment Sections**: Hardened ad-block CSS substring selectors (e.g. `[class*="ad-wrapper"]`) that also matched benign class names like `thread-wrapper` / `thread-list` — entire comment threads could be silently hidden. Attribute selectors must now match at a class-name boundary; the same boundary rule was applied to the JS class-fragment detection.

- **Reliable Link Navigation & Bot Challenges**: Link-click navigations are re-issued with a sanitized header set and real browser UA, so bot-protection 403s no longer appear on first click. Managed challenge pages are now detected and allowed to complete instead of being aborted by auto-retries or replaced with an error page.

- **Renderer Freezes While Foreground**: WebView renderers are pinned at foreground priority so the cached-process freezer can no longer starve them (page dead but UI responsive).

- **Bottom-Bar/WebView Stability**: Touch handling only resizes on gesture completion; split-panel drag commits once at gesture end; scroll-hide hysteresis for the bottom bar.

### ✨ New Features

- **Element Picker Network Blocking**: "Block element" now also blocks the network requests of the picked element and its descendants (media, iframes, scripts), in addition to hiding them. First-party URLs are skipped to keep the page functional.

### 🔧 Internal

- Hidden tabs are paused (JS timers/media) on tab switch and resumed on show.

- Landing page version metadata updated to 1.1.11.

## \[1.1.10] - 2026-10-10

### ✨ New Features

- **File Upload & Save Support**: `onShowFileChooser` override + pending callback state + `ACTION_GET_CONTENT`/`ACTION_CREATE_DOCUMENT` handlers. Situs converter (PNG→PDF, file merger, uploader) sekarang bisa pilih file dari penyimpanan dan situs yang butuh akses penyimpanan (File System Access API) bisa menyimpan file. Support multi-file upload.

- **Geolocation Fix**: `setGeolocationEnabled(true)` — gatekeeper WebView sebelumnya `false` membuat `navigator.geolocation` di JavaScript selalu error walau user sudah kasih izin. BMKG, Maps, dan situs berbasis lokasi sekarang bisa mengambil lokasi.

- **Inactive Tab List (21 Hari)**: Banner tab tidak aktif yang sebelumnya `clickable { }` kosong sekarang expand/collapse menampilkan LazyGrid 2 kolom. Dilengkapi button "Tutup tab tidak aktif" untuk close semua sekaligus, action row dengan count info, animasi `animateContentSize` dan `AnimatedVisibility` yang smooth, icon `Archive`, divider header-content, dan spacing konsisten dengan search bar.

- **Popup Domain Auto-Track**: Semua domain popup yang terdeteksi di `onCreateWindow` otomatis dimasukkan ke `skippedRedirectUrls` supaya `goBack()` langsung skip tanpa perlu heuristic lagi.

- **URL Website Update**: About → website URL diganti dari `https://yue.abiyyu.xyz` ke `https://fazza-abiyyu.github.io/Yue-Browser/`.

### 🐛 Bug Fixes

- **Blank Page Permanen Setelah Error**: Reset state error (`isShowingErrorPage`, `hasReceivedErrorForCurrentLoad`, `lastAutoRetryUrl`, `lastHttpErrorUrl`) sekarang dilakukan di `onPageStarted` — bukan cuma `onPageFinished`. Sebelumnya auto-retry/gagal reload berikutnya kena guard `isShowingErrorPage=true` → `onReceivedError` return diam → WebView blank permanen tanpa error page.

- **Blank Page Saat Reload Error**: Hapus `Cache-Control: max-age=0` dan `Sec-Fetch-Site: same-origin` dari header reload. Server balas `304 Not Modified` → WebView pakai konten error yang ke-cache → reload bikin blank lagi. Sekarang reload pakai header default, cache diurus WebView internal.

- **False Positive Adblock (Adapter/Address/Admin)**: Parser easylist/abpindo sekarang strict — hanya menerima pattern `||domain.com^` dan `|https://domain.com/`, dengan validator `isValidHostname()` (FQDN proper). Keyword `adClassFragments` dipangkas: hapus `ad-`, `ad_`, `promo`, `promotion`, `suggested`, `betting`, `casino`, `gambling`, `slot-`, dll. CSS selector umum dipangkas: hapus `[class*='ad-']`, `[id*='ad-']`, `[class*='promo']`, `[class*='recommend']`, `[id*='google_translate']`.

- **Back Navigasi Masuk Iklan Judol**: `goBack()` rewrite — cek semua consecutive entries di belakang history dan skip semuanya lewat post chain (delayed 80ms antar step). Heuristic `shouldSkipOnBack` diperluas 4-layer detection: skippedRedirectUrls (runtime tracked) → judol keyword standalone (judi, slot, bandar, sbobet, dewa, hikari, bos88, ...) → kombinasi TLD suspect (.bet/.sbs/.gg/.vip/.club) + judol keyword → kombinasi TLD suspect + referral param (?ref=/?aff=/?promo=) → pure ad TLD (.win/.cash) → exact domain list. Semua layer punya whitelist prefix aman (google, youtube, detik, kompas, tokopedia, shopee, gojek, grab, dll).

- **Lint Error (VIBRATE permission, themes v31, AppCompat EditText, ExperimentalGetImage, NewApi)**: Tambah `android.permission.VIBRATE`, split themes jadi `values/themes.xml` + `values-v31/themes.xml`, ganti EditText ke `AppCompatEditText`, tambah opt-in `ExperimentalGetImage` + lint.xml project-wide opt-in.

### 🔧 Adblock Engine Improvements

- **Strict Hostname Validator**: `isValidHostname()` memvalidasi FQDN proper — label tidak kosong, tidak > 63 char, tidak ada karakter ilegal, TLD bukan angka semua. Hanya domain valid yang masuk `hostBlocker`.

- **Strict Easylist/Abpindo Parser**: Hanya menerima 5 pattern yang jelas domainnya (`||domain.com^`, `||domain.com|`, `|https://domain.com/`, `|http://domain.com/`, `domain.com^`). Menolak semua pattern yang ambigu: exception (`@@`), cosmetic selector (`##`), wildcard path, scheme, port, query param.

- **Cosmetic Selector Pruning**: `loadGeneralAdSelectors()` sekarang hanya berisi selector yang sangat spesifik iklan (`[class*='div-gpt-ad']`, `[data-ad*]`, popup/overlay ad spesifik, brand ad network). Selector generik substring semua dihapus.

## \[1.1.9] - 2026-08-29

### 🐛 Bug Fixes

- **Consent Popup False Positives**: Expanded semantic dialog detection (`role="dialog"`, `aria-modal`) and text-based consent matching (cookie, privacy, preferences, TCF, GPC, Google Funding Choices). Consent popups are now protected from adblock CSS and restored via `data-yue-popup` attribute.

- **Layout Breakage on CDN Sites**: Added Brave-style static asset bypass for `.js`, `.css`, fonts, and images on multi-purpose CDNs like `cdnsolutions.media`. Layout assets are no longer blocked at host level, only explicit ad paths.

- **In-Page Script Redirects (Judol)**: Silent `window.location` redirects to third-party ad/judol hosts are now blocked on the main frame without triggering blank pages.

- **Video Speed Stuck After Release**: Rewrote `cancelHold()` with deferred native setter restoration, prototype-chain fallback, and multi-video sweep to prevent playbackRate from staying stuck at 2x.

- **Ad Loader CORS Fallback**: Blocked responses now return `403 Forbidden` without `Access-Control-Allow-Origin` headers, causing ad config endpoints to fail preflight instead of falling back.

### 🔧 Adblock Engine Improvements

- **Minimal CSS Hiding**: Replaced aggressive `height:0 / overflow:hidden / z-index:-1` with `display:none / visibility:hidden / opacity:0` to prevent permanent layout corruption.

- **Expanded Consent Patterns**: Cookie banner and cosmetic filter engines now reject selectors containing generic consent words (`cookie`, `consent`, `gdpr`, `preference`, `privacy`, `policy`, `fundingchoices`, etc.) across class, id, and aria-label attributes.

## \[1.1.8] - 2026-08-29

### 🐛 Bug Fixes

- **Reload Not Working on Blank Pages**: Pull-to-refresh failed to reload pages stuck in a blank loading state. `shouldOverrideUrlLoading` was intercepting the reload and re-posting `loadUrl` via `mainHandler.post`, introducing a delay/race condition. Now `reload()` sets `lastOverrideTime`/`lastOverrideUrl` so the navigation is not intercepted.

- **CSS Missing Due to cdnsolutions.media Blocked**: Domain `cdnsolutions.media` removed from `ad_domains.txt` and `knownAdHosts` to prevent CSS/JS requests from being blocked at the network level. Retained in JS-level detection to hide ad elements from that domain.

- **Ads Leaking (hevexiximyzywy.com)**: Domain `hevexiximyzywy.com` added to `ad_domains.txt`, `knownAdHosts`, and `adDomains` JS detection.

### 🔧 Yue-AdBlock Updates

- **Remote Adblock Rule Expansion**: Added `video_ads.txt` (152 lines), `popup_ads.txt` (223 lines), `anti_adblock_selectors.txt` (128 selectors), and `streaming.json` policy profile. Ad domain list expanded by +2485 domains.

- **Streaming Profile**: New policy profile optimized for video streaming sites with balanced ad blocking.

## \[1.1.7] - 2026-08-28

### ✨ New Features

- **QR/Barcode Scanner**: Built-in scanner reader powered by CameraX + ML Kit Barcode Scanning. Accessible via the scanner icon on the New Tab home page search bar and the search overlay bar. Scanned URLs open directly; non-URL results (text, numbers) are sent through the default search engine. Features a dimmed overlay with a transparent scan window and corner brackets for precise framing.

- **Themed Scanner Icon**: Scanner icon follows the browser's accent color — pink for normal mode, red (`#FF002C`) for incognito mode.

### 🐛 Bug Fixes

- **Ghost Ads / Popunders**: Blocked cross-domain popup windows via `window.open()`, popunder redirects via `location.assign()`/`location.replace()`, clicks on ad-network `<a>` links, and auto-removed ad iframes and video ad players from the DOM.

- **Back Navigation Opening Ads**: Added `markRedirectUrlForSkip()` to track ad redirect URLs. The `goBack()` method now checks the history stack and skips ad-domain entries, navigating directly to the previous legitimate page.

- **Video Ads**: Expanded VAST/VPAID blocking patterns (25+ new signatures including `ad_break`, `adplayer`, `video_ads`, etc.), added detection for ad iframes and video ad players, and blocked 100+ additional video ad networks (Brightcove, Brid.tv, Teads, Connatix, Playwire, etc.).

- **Aggressive Cosmetic Filtering**: Switched from `el.remove()` to CSS-only hiding (`display:none`, `visibility:hidden`) to prevent JavaScript errors on ad-heavy sites. Added periodic DOM rescan (5s interval) to catch dynamically injected ads.

### 🔧 Adblock Engine Improvements

- **Expanded Ad Domain Blocklist**: Added 200+ ad domains across popup networks (shrinkearn, linkvertise, adsco.re), video networks (brightcove, teads, brid.tv, vidoomy), and ad networks (popads, propellerads, adsterra, exoclick, etc.).

- **Enhanced JS-Level Ad Blocking**: `blockAdIframes()` removes `src` attributes from iframes loading ad domains. `blockVideoAdPlayers()` hides elements with ad player classes (preroll, midroll, vast-player, instream).

- **Improved Popup Detection**: Better detection of cross-domain window openings and `<a>` link clicks targeting ad networks.

## \[1.1.6] - 2026-08-27

### ✨ New Features

- **Remote Adblock Engine**: Modular adblock with remote policy sync via Yue-AdBlock Strategy Center (<https://github.com/fazza-abiyyu/Yue-AdBlock>). Four policy profiles (Balanced, Aggressive, Minimal, Anti-Judol), dynamic filter updates without app rebuild, hash-based change detection to minimize bandwidth, and 6-hour cooldown sync on app open.

- **Three-Layer Adblock Architecture**: Strategy (BE policy/rules) → Rules (filter data) → Engine (native Android implementation with HostBlocker, CosmeticService, RedirectService).

- **Host Blocking**: Parses `easylist.txt` and `abpindo.txt` domain patterns (`||domain.com^`, `|https://domain.com/`) for network-level ad blocking with whitelist support and fallback domains.

- **Redirect Bypass**: Detects ad-network redirect chains (e.g., shrinkearn.com → tpi.li) and extracts final target URLs directly, bypassing intermediate ad pages for download links.

### 🏗️ Refactored

- **AdBlockManager → AdBlockEngine**: Full modularization into services — `BlockingService`, `RedirectService`, `CosmeticService`, with clear separation of concerns for maintainability.

- **BE Pattern**: Yue-AdBlock backend follows cp-center/elysia pattern — Elysia + OData v4 + Zod validation, deployed on Vercel with Bun runtime.

### 🐛 Bug Fixes

- **Blank/White Screens**: Switched from aggressive DOM removal (`el.remove()`) to CSS-only hiding (`display:none`, `visibility:hidden`, `height:0`) to prevent site JavaScript errors.

- **Permission Popups Not Showing**: Fixed `onPermissionRequest()` and `onGeolocationPermissionsShowPrompt()` to not prematurely deny before system permission dialogs complete.

- **Clicks Not Working**: Removed `pointer-events: none` CSS injection and stopped `breakAdTimers()` from blocking legitimate click handlers.

- **Back Navigation Broken**: Removed HTTPS upgrade for IP addresses and added `suppressAutoSave` flag to prevent corrupted WebView state from being saved during error page loads.

- **State JSON Corruption**: Added `stateWriteLock` (write lock) to prevent concurrent JSON file write race conditions during tab state restoration.

- **Adsco.re Ads Not Blocked**: Added `parseHostPatternsFromList()` to parse easylist.txt domain patterns into HostBlocker.

- **Cleartext Traffic Blocked**: Set `cleartextTrafficPermitted=true` in network security config and AndroidManifest for all domains.

## \[1.1.5] - 2026-08-20

### ✨ New Features

- **Set Default Browser Setting**: Added an option under General settings to set Yue Browser as the default system browser with dynamic status check using `RoleManager` (Android 10+) and system settings fallback. Fully localized in English and Indonesian.

- **Block External App Redirects Setting**: Added a Privacy & Security toggle to prevent redirects or link clicks from launching external apps (e.g. Facebook, Play Store) and force them to load inside the browser. Fully localized in English and Indonesian.

### 🐛 Bug Fixes

- **Background WebView Crash Recovery**: Handle WebView rendering process crashes programmatically in `onRenderProcessGone` by scheduling an automatic page reload, and manage WebView resources during Activity pause/resume.

- **Media Player False Notifications**: Added validation to prevent empty media player notifications from appearing before media playback has actually started.

- **Incognito Back History Restoration**: Fixed an issue where incognito tabs lost their navigation history (back/forward state) after being restored from the background.

## \[1.1.4] - 2026-08-13

### 🐛 Bug Fixes

- **Password Import**: Add dynamic CSV column header mapping in `ExportImportHelper` to resolve failures when importing Firefox-style exported passwords

## \[1.1.3] - 2026-08-13

### 🐛 Bug Fixes

- **APK Installer**: Add `REQUEST_INSTALL_PACKAGES` permission in Manifest to fix direct APK installation failures on Android 8.0+

- **Incognito Private Keyboard**: Enforce private keyboard mode (`IME_FLAG_NO_PERSONALIZED_LEARNING`) inside web input fields when using private/incognito tabs

- **Theme Selector**: Fix Drawer Menu theme toggle out-of-sync behavior when using system theme settings in dark mode

## \[1.1.2] - 2026-08-11

### ✨ New Features

- **Site Permissions Screen**: Add per-site permission management screen (`SitePermissionsScreen.kt`) with Location, Camera, and Microphone overrides and one-click reset

- **IP & DNS Checker Screen**: Add network diagnostics screen (`IpDnsCheckerScreen.kt`) that detects active VPN/Proxy transports via `ConnectivityManager`

- **Security & Privacy Settings**: Add HTTPS-Only Mode, Do-Not-Track, third-party cookie blocking, fingerprint protection, referrer control, and Safe Browsing toggles, plus per-domain permission persistence

### 📝 Documentation

- Rewrite all `docs/` guides with relative source-file paths (GitHub-safe) and reusable code references

- Clean up `README.md`: add `public/preview` screenshots, tidy feature list, and link to feature docs

***

## \[1.1.1] - 2026-08-04

### 🐛 Bug Fixes

- **Fix tab state corruption**: Prevent unwanted empty popup tab creation during state restore and tab switching by adding `suppressPopupCreation` flag and serializing `writeTabsState` with mutex

- **Fix hold speed bug**: Save original video rate for all videos (including paused ones) to prevent race condition where video stays stuck in 2x speed after releasing hold gesture

- **Fix scroll false-trigger refresh**: Add dynamic scroll position detection to prevent pull-to-refresh from accidentally triggering on manga/comic sites when scrolling down

- **Fix group drag-drop**: Fix group detail drag-drop zone not detecting drops due to stale state capture in `pointerInput`

- **Fix PiP video pausing**: Prevent video from pausing and force single-pane view when entering Picture-in-Picture mode

- **Fix PiP UI overlays**: Hide all UI overlays (tab switcher, menu sheet) when entering PiP mode

- **Fix PiP lifecycle**: Override 1-parameter callback and sync PiP state correctly in `onResume`

- **Fix adblock video visibility**: Restore video visibility after ad is skipped by moving `hideAdUI` outside conditional block

- **Fix tabs\_state.json writes**: Ensure atomic writes using temporary file rename strategy

### ✨ New Features

- **Picture-in-Picture (PiP)**: Implement automatic PiP lifecycle in MainActivity with DOM isolation and settings toggle

- **URL Probing & Smart Filename**: Implement URL probing and intelligent filename extraction for download initialization

- **Adblock Sponsored/Promoted Selectors**: Add sponsored and promoted ad selectors for better ad detection

- **Top Bar Component**: Add top bar component and refine bottom bar split tab slot management

### ⚡ Performance Improvements

- **Adblock Optimization**: Optimize YouTube ad blocker with CSS `:has()` selectors and event-driven skipping

- **Adblock Filter Loading**: Refactor adblock filter loading logic for better performance

- **Undo-Close-Tab Timer**: Optimize undo-close-tab timer with ViewModel jobs for better lifecycle management

### 🔧 Refactoring

- **Adblock Architecture**: Rewrite adblock filter loading logic and remove auto sync on app launch

- **Error Handling**: Improve WebView error handling and search overlay behavior

- **Tablet Detection**: Improve tablet detection and refine UI layout responsiveness

- **Element Picker**: Optimize element picker hit-testing and pointer-events handling

### 📝 Landing Page Updates

- Updated "Encrypted Backup" → "Encrypted Password Vault" with clear description that only password data is encrypted (AES-256)

- All download buttons now point to GitHub releases page

- Removed "judol" / gambling references from marquee, adblock description, and statistics

- Version display updated to 1.1.1

### 🗑️ Removed

- Commented out Auto PIP settings option in SettingsScreen

- Removed auto adblock filter synchronization on app launch

***

## \[1.1.0] - Previous Release

_Refer to git history for changes in previous releases._
