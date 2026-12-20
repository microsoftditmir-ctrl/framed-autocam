# Framed AutoCam v3 (Android)

An on-device "find me the best shot" camera, inspired by the iPhone Framed app. No internet permission, no accounts.

- **Auto Frame:** scans wide, finds the main subject (faces first, then objects, then a contrast fallback), zooms in and guides you to a rule-of-thirds spot. Faces go on the upper third line.
- **Auto-shot:** fires when you hold steady on the target (toggle off for manual).
- **Camera controls:** lens buttons (0.6x to 10x, from your phone's real zoom range), pinch zoom, tap to focus, flash, volume-button shutter.
- **Composition aids:** rule-of-thirds grid (toggle) and a level line that turns green when you're straight.
- **Film looks with live preview:** Kodak Gold, Portra 400, Cine 800T, Faded, B&W Tri-X. The preview shows the color grade; the saved photo also gets vignette and grain. Photos go to `Pictures/FramedAutoCam`.

## Build the APK
1. Create a GitHub repo and upload everything in this folder (including `.github`).
2. The "Build Debug APK" workflow runs automatically (Actions tab). Download the `FramedAutoCam-debug-apk` artifact.
3. Unzip it, copy `app-debug.apk` to your phone, open it and allow installs from that source.

Or open the folder in Android Studio and press Run with your phone plugged in.
