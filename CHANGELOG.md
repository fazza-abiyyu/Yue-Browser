# Changelog

All notable changes to this project will be documented in this file.

## [1.1.17] - 2026-12-31

### Changed
- Adblock blocked-elements list now shows newest picked domains/selectors first, with an i18n sort hint.
- Update check now runs automatically at most once per 24 hours and shows a one-time notification when a newer version is available (no repeated popup on every launch; manual check in Settings remains).

### Fixed
- Long-press image/link "Download" now infers file extensions more reliably (MIME type normalization and URL query hints like `format`/`fm`/`ext`).
- Background playback (when enabled) no longer pauses when switching to another existing tab.
- When background playback is disabled, media pauses when opening the tab switcher and resumes when returning.

## [1.1.16] - 2026-12-23

### Added
- Manual update check in Settings → About. Checks the latest GitHub release and opens the release page when an update is available.

### Changed
- Camera/microphone/location permission prompt now uses a Yue-themed dialog (EN/ID).

### Fixed
- Gambling content scan now detects multilingual spin-wheel prelander pages (ID/MS/EN/ZH/TH/VI/MY) that hide gambling intent behind prize/claim CTAs.
- Tab switcher: inactive tabs move to archive, group cards use full border, and new tabs created from a group stay in that group.

## [1.1.15] - 2026-12-17

### Added
- Gambling content scan for unknown domains, with a Block/Allow prompt and an auto-block option.
- Optional gambling domain reporting (host/path/signals only) and server-verified `host_domains.txt` sync.
- External app redirect prompt before opening another app; ambiguous redirects are blocked by default.
- Incognito tab switcher can return to normal tabs without unlocking private tabs.

### Changed
- Gambling prompt/blocked page restyled to match Yue theme (EN/ID).
- Undo close-tab banner repositioned; fullscreen orientation lock is remembered per session.

### Fixed
- Blocked domains can no longer be reopened via reload/history/back-forward cache.
- Back from a blocked page skips blocked history entries.
- Fixed Shopee being blocked by popup-scoped/adblock navigation handling.
- Fixed OAuth/login popups being wrongly treated as ad redirects.
- Improved detection for late-rendering CJK/register-form gambling pages.

### Removed
- Adblock filtering profile picker; sync uses the default server policy.

## [1.1.14] - 2026-12-09

### Added
- Adblock filter profiles (Balanced, Aggressive, Minimal, Anti-Gambling, Streaming).
- Long-press menu for images and links (open/copy/download/share). Video long-press still controls speed.
- History date filters: All / Today / 7 days / 30 days.
- Blob/data URL downloads, including converter/PDF flows and `window.open` blob popups.

### Changed
- Tab count badge centered in tab switcher and bottom bar.
- Download filename/extension detection improved (Content-Disposition first, range fallback when HEAD fails).
- Fullscreen lock button stays visible longer and reappears on rotation changes.

### Fixed
- CSS/stylesheets no longer blocked by adblock; failed stylesheet loads get one retry after page finish.
- History no longer records internal URLs (`data:`, `about:`, `blob:`, `javascript:`, `chrome-error:`, `yue://`) and caps entries at 3000.
- Download links/buttons no longer swallowed by adblock click capture.
- Stale downloads can be resumed after app restart; partial chunk downloads fail instead of being marked complete.

## [1.1.13] - 2026-11-08

### Added
- Customizable drawer menu (reorder, hide items, grid presets, Site Settings shortcut).
- Home shortcut controls and search-engine quick switch on the new-tab page.
- QR/barcode scanner upgrades: pinch-to-zoom, torch, scan from image, custom icons.
- Settings layout refresh and design-token foundation (`YueColors/Shapes/Typography/Dimens`).

### Changed
- Browser bars slimmer (48dp) with forward button, back-to-home, undo close tab; FAB removed.
- Incognito navbar keeps normal surface/colors, with red accent for private actions/icons.
- Engine menu anchored under icon; neutral hover/ripple.

### Fixed
- WebLock PIN now verifies only on the 6th digit.
- "Close all tabs" no longer wipes incognito tabs.
- Popup protection fixes (`data:` fallback, replacement tab resume).
- Undo close-tab no longer depends on a 4-second timer.

## [1.1.12] - 2026-11-06

### Added
- Native element-picker toolbar (HOLD/BULK mode, count, clear/delete/close).
- Persistent per-domain element blocking; selectors from incognito tabs are stored as private.
- Lazy remote filter download with 24-hour disk cache.

### Changed
- Gambling keyword detection uses cached assets/results to reduce per-request I/O.
- Picker overlay repositioning throttled during scroll/resize.

### Fixed
- HOLD mode no longer breaks page scrolling.
- Picker listeners/toolbar no longer get stuck after close or reload.
- Delete works reliably when some picked elements are detached.
- Shortener redirect targets (query/fragment/base64) handled correctly.
- Removed over-broad query-param adblock rules that broke video/CDN requests.

## [1.1.11] - 2026-11-01

### Added
- Element picker can also block network requests from picked elements (first-party URLs skipped).

### Changed
- Adblock filter parsing moved off main thread with one-time init guard.
- Tab thumbnails captured async (PixelCopy); tab state save/restore work moved off main thread and debounced.
- Cosmetic adblock scans debounced; periodic rescans start after page load.
- Hidden tabs pause JS timers/media and resume on show.

### Fixed
- Cosmetic selectors no longer hide legitimate comment/thread content.
- Link navigations retried with sanitized headers/UA for bot-protection 403 cases.
- Cloudflare/managed challenges allowed to complete instead of being interrupted.
- WebView renderers kept at foreground priority to avoid freezes.

## [1.1.10] - 2026-10-10

### Added
- File upload/save support (`onShowFileChooser`, multi-file, `ACTION_OPEN_DOCUMENT` / `ACTION_CREATE_DOCUMENT`).
- Inactive tabs (21 days) list with expand/collapse and “close inactive tabs”.
- IP & DNS checker entry and related settings updates (see 1.1.2 notes for screen).

### Changed
- About website URL updated to `https://fazza-abiyyu.github.io/Yue-Browser/`.
- Popup domains auto-tracked so back navigation can skip them.

### Fixed
- Geolocation enabled in WebView settings.
- Blank page after error/reload fixed by resetting error state on page start and removing problematic reload headers.
- Adblock false positives reduced (strict host parsing, pruned generic selectors/keywords).
- Back navigation skips gambling/ad redirect chains more reliably.

## [1.1.9] - 2026-08-29

### Fixed
- Consent/cookie popups no longer hidden by adblock; consent dialogs restored.
- CDN asset bypass prevents layout breakage on multi-purpose CDNs.
- In-page JS redirects to gambling/ad hosts blocked on main frame.
- Video hold-speed no longer gets stuck after release.
- Blocked ad responses return 403 without CORS headers to avoid fallback loads.

## [1.1.8] - 2026-08-29

### Fixed
- Pull-to-refresh works on blank/loading-stuck pages.
- `cdnsolutions.media` no longer breaks CSS/JS loading.
- Added `hevexiximyzywy.com` to blocklists.

### Changed
- Remote adblock rules expanded (video/popup/anti-adblock lists, streaming profile).

## [1.1.7] - 2026-08-28

### Added
- Built-in QR/barcode scanner (CameraX + ML Kit) from home/search bar.

### Fixed
- Popunders/cross-domain popup ads blocked; back navigation skips ad redirect entries.
- Video ad detection/blocking expanded; cosmetic filtering switched to CSS hide (no DOM removal).

## [1.1.6] - 2026-08-27

### Added
- Remote adblock engine (Yue-AdBlock policy sync, host blocking, redirect bypass).

### Changed
- Adblock refactored into modular services (`BlockingService`, `RedirectService`, `CosmeticService`).

### Fixed
- Blank screens from aggressive DOM removal.
- Permission prompt handling, click blocking, back navigation, and tab-state write races.
- Cleartext traffic config and adsco.re host parsing.

## [1.1.5] - 2026-08-20

### Added
- “Set default browser” setting.
- “Block external app redirects” setting.

### Fixed
- WebView render-process crash recovery.
- Empty media notification prevention.
- Incognito back/forward history restoration.

## [1.1.4] - 2026-08-13

### Fixed
- Password CSV import supports Firefox-style column headers.

## [1.1.3] - 2026-08-13

### Fixed
- APK install permission for Android 8.0+.
- Incognito web inputs use private IME mode.
- Theme selector sync when system dark mode is active.

## [1.1.2] - 2026-08-11

### Added
- Site Permissions screen (location/camera/mic per-site overrides).
- IP & DNS checker screen.
- Privacy & security toggles (HTTPS-Only, DNT, third-party cookies, fingerprint protection, referrer control, Safe Browsing).

### Changed
- Docs and README refreshed.

## [1.1.1] - 2026-08-04

### Added
- Picture-in-Picture lifecycle handling.
- Download URL probing and smarter filename extraction.

### Fixed
- Tab state restore corruption, hold-speed stuck bug, pull-to-refresh false trigger, group drag/drop, PiP pause/UI issues, and tab-state write safety.

### Changed
- Adblock performance/selector handling improvements.
- Landing page copy/version updates.

## [1.1.0]

- Initial public releases (see git history for early details).
