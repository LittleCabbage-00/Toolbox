# Toolbox v3.1.0

Five application and release commits since 3.0.0: fixes to initial Bing daily wallpaper loading and portrait aspect ratios, web ad blocking, grouped and sortable bookmarks, explicit User-Agent switching, and final preparation of version 3.1.0 with an adaptive Material icon.

## Major changes

### Fix initial Bing wallpaper loading ([5772dbf](https://github.com/LittleCabbage-00/Toolbox/commit/5772dbf))

- Fixed daily wallpaper loading on the home screen when the network is not yet ready at first launch.
- Show cached wallpaper on the first frame and retry a limited number of times to avoid leaving a blank placeholder indefinitely.

### Bing wallpaper portrait display and cache rebuilding ([5446069](https://github.com/LittleCabbage-00/Toolbox/commit/5446069), [ec4f0d1](https://github.com/LittleCabbage-00/Toolbox/commit/ec4f0d1))

- Fixed incomplete home-screen images on portrait devices when using landscape caches or caches with an outdated aspect ratio.
- `ensurePortrait` no longer returns early because an old cache exists; it regenerates portrait wallpaper if the aspect ratio does not match.
- Display a cached thumbnail immediately, then load a sharp image fitted to the screen in the background to reduce white flashes and abrupt transitions.

## Browser

### Ad blocking, bookmarks and User-Agent improvements ([b6fc5c1](https://github.com/LittleCabbage-00/Toolbox/commit/b6fc5c1))

- Bundled snapshots of EasyList and EasyList China. Toggle ad blocking in the browser menu or manually update rules in Settings.
- Ad blocking processes only subresources, not the main document, avoiding CSS, script or page-content failures during initial navigation.
- Bookmarks support folders, editing titles and URLs, a horizontally scrolling bookmark bar, and touch-and-hold drag sorting within the root or a folder. Order is saved on release without moving bookmarks between folders.
- Explicit mobile, desktop and custom User-Agent modes. Desktop uses a full Windows Chrome identifier; mobile uses Android Chrome. Switching reloads existing tabs.
- Improved the browser bottom bar, menu icons, history and bookmark screens, dark mode and state retention across orientation changes.
- The API debugging tool automatically chooses its request body based on raw or form input and removes redundant send controls.

## Interface and behavior adjustments

### Final preparation of 3.1.0 ([d6557cc](https://github.com/LittleCabbage-00/Toolbox/commit/d6557cc))

- Updated the version to `3.1.0 (3010000)`; `compileSdk` and `targetSdk` remain 37.
- Replaced the icon with an adaptive Material icon compatible with round and rounded-square launcher masks.
- Bing daily wallpaper is no longer automatically saved to the gallery. Save today's wallpaper manually under Settings → Wallpaper saving.
- Updated README to document current browser, download, bookmark, ad-blocking and permission behavior.

## Commit history

```text
5772dbf fix: initial Bing wallpaper loading failure
5446069 fix: initial Bing wallpaper loading and portrait aspect ratio
ec4f0d1 fix: ensurePortrait early return prevented rebuilding outdated caches
b6fc5c1 release: prepare version 3.1.0
d6557cc release: finalize Toolbox 3.1.0
```

## Known limitations

- Web media protected by DRM, login state, cookies, anti-hotlinking or `blob:` URLs may not be downloadable or convertible.
- Access to `Android/data` and `Android/obb` on Android 11 and later is determined by DocumentsUI and ROM policy; the app cannot bypass platform restrictions.
- SM3 and SHA-256 are irreversible hashes; Base64 is encoding, not encryption.
