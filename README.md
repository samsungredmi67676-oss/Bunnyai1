# Bunny AI — Android research build

Bunny AI is a native Kotlin Android foundation for a screen-perception and accessibility-based game agent.

## Current implementation status

- Native Android app and basic dashboard: implemented.
- MediaProjection consent flow and foreground capture service: implemented.
- AccessibilityService gesture capability: implemented, but no gameplay gestures are issued automatically.
- Frame acquisition and analysis interface: implemented.
- Bunny Runner 3D object detection, path geometry, turn timing, level transitions, ads/interruption classifier, adaptive learning: **not implemented**. The current vision engine deliberately returns UNKNOWN and the controller must fail closed.
- Real-device overnight stability and gameplay progression: **not tested**.

This is intentional: without representative game screenshots/video, a generic motion detector cannot safely infer the bunny's lane, path topology, corner timing, or UI state. Random taps would make the app less reliable and could interact with unrelated screens.

## Build

A GitHub Actions workflow builds a debug APK on every push and on manual dispatch. Open the repository's **Actions** tab, select **Android Debug APK**, and download the **BunnyAI-debug-apk** artifact from a successful run.

## Android setup

1. Install the debug APK.
2. Open Bunny AI and enable its Accessibility service in Android Settings.
3. Keep Bunny Runner 3D in the foreground.
4. Press **START AUTONOMOUS AI** and approve Android's screen-capture prompt.
5. Press **STOP AI** to end capture.

The app currently observes only; it does not yet play the game autonomously.

## Required next calibration material

Provide a short screen recording (ideally 30–90 seconds) showing:
- the bunny approaching and taking several left/right turns;
- a level completion and next-level transition;
- a failure/restart screen, if present;
- any ordinary interruption screens.

Also provide device resolution and Android version. With these samples, the game-specific vision and decision policy can be implemented and evaluated rather than guessed.

## Platform limitations

MediaProjection requires user consent for each capture session on modern Android. Android may terminate long-running work due to battery management, memory pressure, force-stop, reboot, screen-lock behavior, or vendor-specific background limits. A foreground notification improves visibility but does not guarantee uninterrupted overnight operation. Ads are treated as external/untrusted screens; this build does not dismiss or bypass advertisements.
