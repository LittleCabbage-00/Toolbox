# Toolbox for Android

A local Android toolbox built with Material Design, dark-mode support, and edge-to-edge layout. Current version: 3.1.1. `compileSdk` / `targetSdk`: 37. Minimum supported version: Android 8.0 (API 26).

## 3.1.1 Fixes

- Fixed the scanner preview remaining black after the camera permission was requested and granted for the first time. The app now rechecks an existing `SurfaceView` and starts the camera preview immediately.

## 3.1.0 Overview

- Browser bookmarks now support folders, editing, a top bookmark bar, and long-press drag-and-drop sorting within the current group.
- User-Agent switching now offers three explicit modes: Mobile, Desktop, and Custom. Existing tabs reload after switching.
- Built-in EasyList / EasyList China ad-blocking rules can be toggled quickly in the browser and manually updated in Settings.
- The Bing wallpaper on the home page is for display and caching only. It is no longer automatically saved to the photo gallery; saving must be triggered manually in Settings.
- The app uses an adaptive Material icon compatible with circular and rounded-square masks in mainstream Android launchers.

## Features

- Text security tools: AES-256-GCM, SM4-GCM, RSA-2048 OAEP, SM2, SM3, and SHA-256.
- File encryption/decryption: AES-256-GCM, SM4-GCM, RSA-OAEP hybrid encryption, and SM2 hybrid encryption. Supports streaming large files and legacy AES files.
- QR/barcode scanning: continuous camera scanning, gallery recognition, flashlight, copy results, and open URLs.
- Built-in browser: closable tabs, Mobile / Desktop / Custom User-Agent, find in page, sharing, page information, long-press resource downloads, and independent browsing history.
- Web ad blocking: built-in EasyList and EasyList China network rules, with one-tap browser controls and manual rule updates in Settings.
- Download manager: OkHttp foreground service, notification progress, pause, resume, and cancel. Saves to the public `Download/Toolbox` folder; records and files can be deleted separately.
- Lightweight terminal: App, Root, and Shizuku execution modes; command templates can be added, edited, and deleted. Includes a Scene activation example.
- Utilities: Base64 / URL / Hex encoding and decoding, JSON formatting, compression, timestamps, UUIDs, password generation, unit conversion, and more.
- System DocumentsUI: resolves the system directory picker used by different ROMs and prioritizes DocumentsUI.
- FFmpeg media tools: convert local files or media discovered on web pages to MP4, MKV, MP3, M4A, or FLAC, with particular support for m3u8 merging and remuxing.
- Browser bookmarks: folders, favorites, search, editing, opening, individual deletion, and clearing. Long-press a bookmark to drag it up or down within the current root or folder.
- Network diagnostics: URL parsing, DNS lookup, HTTP response-header inspection, and an HTTP API debugging tool for constructing requests and inspecting responses and status codes.
- Bing daily wallpapers: home-page display, gallery browsing, date selection, and manual saving.

> Base64 is an encoding format, not encryption. SM3 and SHA-256 are one-way hashes, so they are not included in the file encryption/decryption algorithm list.

## Usage

### App language

Open **Settings → App language** to select English, Simplified Chinese (简体中文), or Follow system. The English resources are the default fallback. The selection is retained on restart and also integrates with Android's per-app language controls on Android 13 and later.

The app's interface, help, dialogs, diagnostics, accessibility descriptions and download messages are localized. Web pages, media titles, shell output, user-entered data and other third-party content remain in the language supplied by their source. Language changes do not change the configured search engine, homepage, bookmarks or download files.


### Text and file encryption/decryption

AES and SM4 use a password. For RSA and SM2, generate a key pair in the page: paste the public key for encryption and the private key for decryption. Asymmetric file encryption uses a hybrid scheme (RSA/SM2 wraps a randomly generated session key, while AES/SM4-GCM encrypts the file contents) to avoid the file-size limitations of direct asymmetric encryption. Ciphertext contains a random salt, IV, algorithm identifier, and authentication tag. Incorrect passwords or keys, and tampered files, fail authentication.

File access uses the `content://` URIs returned by the Storage Access Framework; broad storage permissions are not requested. Algorithm selection, input, and selected files are retained when changing screen orientation.

### Browser and downloads

The browser bottom bar provides Home, Forward, Back, Tabs, and an icon-based function menu, with consistent click animations. Tabs preserve their full WebView state and do not reload when the screen rotates. User-Agent offers three explicit modes: Mobile, Desktop, and Custom. Desktop uses a full Windows Chrome identifier; Mobile uses a full Android Chrome identifier. Open tabs reload after a mode change. Browsing history has its own page for viewing, searching, deleting individual entries, or clearing all entries. Settings also provides a history entry point and controls for whether history is saved and whether it appears on the search page.

Bookmarks are grouped into “Bookmark bar” and folders. You can create folders, edit bookmark titles and addresses, and long-press a bookmark to drag it up or down within the current group. The new order is saved when you release it. Sorting affects only the current group and does not change folder membership. The browser's top bookmark bar scrolls horizontally; tapping a folder opens its bookmarks for direct access.

Web ad blocking is enabled by default. The app ships with snapshots of EasyList and EasyList China and blocks common ad requests at the domain level. Use the browser function menu for quick toggling. In Settings, “Block web ads” displays rule status and allows manual updates. If an update fails, the last successfully downloaded rules (or the bundled rules) remain in use, and normal browsing is unaffected. The current implementation focuses on network-request blocking and does not modify page elements. Rule sources: [EasyList](https://easylist.to/) and [EasyList China](https://easylist.to/).

Web downloads and long-press downloads of images, files, and links use the app's download pipeline. Valid direct HTTP(S) image URLs are downloaded unchanged when possible, reusing the Accept, language, Origin, Fetch Metadata, and responsive-image request headers used by WebView when it successfully loaded the resource. When anti-hotlinking information is required, the request inherits the current page's User-Agent, cookies, and Referer. If the server returns 401/403 or an HTML placeholder, the app retries without the Referer and then without the page cookies, accommodating both image hosts that require a source page and those that reject external sources. Lazy-loaded images support protocol-relative and page-relative URLs as well as CSS `background-image`. `data:` images are decoded directly in the app. `blob:` images are read in the original page context and transferred in 256 KiB chunks. They then enter the same download record and are saved to `Download/Toolbox`. The download manager displays active tasks and history and supports pause, resume, cancel, and individual deletion. When deleting, selecting “Also delete file” removes both the record and the actual file; otherwise, only the record is removed.

The browser menu is a bottom-up icon grid: four columns on phones and six columns in landscape or on tablets, where the grid expands fully. Resource sniffing combines WebView requests, HTML media elements, and Performance Resource Timing results. When tapped, it also sends small probe requests (`Range: bytes=0-65535`) with credentials to recently captured media URLs to discover manifests returned dynamically according to playback position. It does not create a MediaCodec instance or change the page player's position or playback state. Results are normalized per player session by CDN token, expiration time, quality directory, and segment index. Only the latest m3u8 is retained for each video, preventing thousands of segments from accumulating during long playback. After sniffing, deduplicated resources are shown for the user to select before the app's download manager invokes FFmpeg to merge and convert the video. Default video formats (MP4/MKV) and audio formats (MP3/M4A/FLAC) can be selected in Settings. Downloads, conversion, notifications, pause, restart, cancel, and record deletion all use the same task system. Resources protected by DRM, `blob:` URLs, login cookies, or site anti-hotlinking measures are not guaranteed to be convertible. Sniffing, parsing, and sorting run on background threads and do not block the UI.

### FFmpeg audio/video conversion

Select local media through SAF. Web m3u8 playlists and ordinary media URLs can be passed directly from browser resource sniffing. Remote media is delivered to FFmpeg through a temporary proxy bound only to the local loopback address. OkHttp fetches the media and supports HTTPS, cookies, Referer, and Range; HLS child playlists, segments, and key URLs are rewritten as needed. HLS downloads use bounded eight-way prefetching. Subsequent segments are prepared in parallel while preserving the original segment order and AES decryption order. Each prefetched segment is limited to 16 MiB. Prefetch connections use a short 15-second timeout. Oversized segments, timeouts, or prefetch failures automatically fall back to ordinary streaming requests without the short timeout, preventing an abnormal concurrent connection from stalling the entire task.

For pseudo-live VOD playlists that continue growing without `#EXT-X-ENDLIST`, the proxy keeps refreshing the playlist and appending new segments. It freezes the playlist only after the server explicitly ends it or the final segment remains stable across checks. It also forces processing to start at index 0, avoiding a snapshot containing only the first few dozen seconds or missing the beginning. FFmpeg performs local reading and conversion. MP4/MKV defaults to lossless remuxing when possible; MP3, M4A, and FLAC re-encode the audio track. Conversion is completed in the app cache and then written to the destination URI selected by the user.

The project uses `dev.ffmpegkit-maintained:ffmpeg-kit-full:8.1.7` (the community-maintained FFmpeg 8.1 LTS build). Distributed apps must retain the licenses and attributions for FFmpeg, FFmpegKit, and their LGPL components. If a GPL build or GPL encoder is used in the future, the corresponding GPL terms must also be followed.

### System DocumentsUI and Android/data

“Open system file manager” checks which system component the current ROM resolves for `ACTION_OPEN_DOCUMENT_TREE`, prioritizes the system DocumentsUI, and requests `Android/data` as the initial location. It does not open the home page of the manufacturer's ordinary file manager.

On Android 11 and later, the system prevents third-party apps from granting access to `Android/data` and `Android/obb` through `ACTION_OPEN_DOCUMENT` / `ACTION_OPEN_DOCUMENT_TREE`. The app cannot legitimately bypass this platform restriction. If a ROM's DocumentsUI still provides access, its actual behavior determines what is available.

### Permissions

Camera permission is requested only before live scanning. Android 13+ notification permission is requested only before download notifications are posted. On Android 8–9, legacy storage permission is requested only when manually saving a wallpaper to a public directory. SAF is used for file and image selection, so traditional storage permissions are not required.

## Build

- Android Gradle Plugin 9.1.1 / Gradle 9.3.1 / JDK 17
- ZXing Core 3.5.4 / Material Components 1.14.0
- Bouncy Castle 1.82 / Shizuku API 13.1.5 / OkHttp 4.12.0 / FFmpegKit maintained 8.1.7
- The official distribution build targets `arm64-v8a`. FFmpeg maintained 8.1.7 does not provide a usable `armeabi-v7a` native library, so a 32-bit APK with incomplete media functionality is not generated.
- Release builds enable R8, resource shrinking, and native-library compression by default. The current unsigned APK measures approximately 16.2 MiB. Debug builds include debugging symbols and do not shrink code, so a noticeably larger size is expected.

```shell
./gradlew testDebugUnitTest assembleDebug lintDebug
./gradlew assembleRelease
```

## Code structure

- `Activities/`: screens and interaction logic.
- `Browser/`: browser history, download models, and persistence.
- `Utils/CryptoEngine.kt`: unified entry point for text algorithms.
- `Utils/FileCrypto.kt`: versioned, streaming file encryption/decryption and legacy-format compatibility.
- `Utils/ShellCommandExecutor.kt`, `shizuku/`: terminal execution and Shizuku lifecycle.
- `Utils/SystemFileManagerLauncher.kt`: DocumentsUI resolution, targeted launch, and standard-entry fallback.

All encryption and decryption are performed locally. Back up private keys and passwords securely; encrypted data cannot be recovered if they are lost. Legacy image preview still uses the historical AES/ECB format for compatibility only; it is not recommended for sensitive data.
