# Toolbox v3.1.1

A maintenance release since 3.1.0, focused on fixing the QR scanner's black preview after first-time camera permission and introducing automated builds and releases.

## Fix black scanner preview after initial authorization

### Synchronize camera permission and Surface lifecycle

- When first opening the scanner, the `SurfaceView` may already exist before camera permission is granted. The original code only re-registered callbacks after authorization and could miss an earlier `surfaceCreated` event, leaving the screen black.
- The permission callback now checks the existing Surface on the next frame. Preview starts as soon as the page is resumed, permission is granted and the Surface is ready.
- Camera permission is checked again when returning from system settings, allowing preview to resume after a previously denied permission is enabled manually.
- Camera opening waits for all three conditions (resumed page, granted permission and valid Surface) to prevent duplicate opening or preview startup in the background.

## Engineering and release

### Remove local Claude configuration

- Removed the project's local `.claude` permission configuration and added ignore rules. The repository no longer includes Claude contributor or local tool information.

### GitHub Actions automated releases

- Added `.github/workflows/release.yml`.
- On pushes of `v*` tags, Actions builds the `arm64-v8a` release APK using JDK 17.
- The workflow generates a temporary signature, verifies the APK, uploads an Actions artifact, and automatically creates a GitHub Release with the APK attached.

## Version information

- Version: `3.1.1 (3010100)`
- Minimum OS: Android 8.0 (API 26)
- Target SDK: API 37
- Release ABI: `arm64-v8a`

> CI uses a temporary debug keystore to generate an installable APK. For app-store distribution, configure your production signing certificate in repository Secrets and replace the signing step.
