# Finding whisp codes in the camera

The camera offers "Add @username" when a whisp code (`whisp://add/<username>`) is in the viewfinder, and on review when a photo you took has one. This page records why each platform does it the way it does.

## What other apps do

- **Snapchat** detects codes automatically in the main camera and shows a banner to tap. On some older phones you take a Snap first ([Snap help](https://help.snapchat.com/hc/en-us/articles/7012376161556-What-can-I-scan-with-the-Snapchat-Camera)).
- **iOS Camera, Samsung Camera and Pixel Camera** detect codes in photo mode only and show a tappable chip ([Apple](https://support.apple.com/guide/iphone/scan-a-qr-code-iphe8bda8762/ios), [Samsung](https://www.samsung.com/us/support/answer/ANS10001925/)).
- **Instagram, TikTok, LINE and Discord** use a separate scanner screen.

whisp follows Snapchat and the system cameras:

- a chip, never an automatic action;
- only while the viewfinder is idle, so not while recording or reviewing;
- your own code is ignored.

## iOS: `AVCaptureMetadataOutput`

The capture session gets one `AVCaptureMetadataOutput` with `.qr` only, next to the photo and movie outputs:

- It is how Apple's own Camera behaves (Apple doesn't document the API Camera uses).
- It adds no stream and gives the app no frames.
- Apple's guidance is to enable only the types you need ([WWDC13 610](https://asciiwwdc.com/2013/sessions/610)).

Payloads are passed on at most every 250 ms per code. The chip clears 1.5 s after the code was last seen.

Not measured: there was no physical iPhone. The Simulator has no camera.

## Android: copy the preview, read it with ML Kit

The usual approach is a CameraX `ImageAnalysis` use case plus ML Kit. We measured it against copying the viewfinder's SurfaceView with `PixelCopy`, using `apps/android/camerabench`, on a Pixel 8 Pro (Android 17, CameraX 1.7.0, unbundled ML Kit 18.3.1).

How it was measured:

- Each setup binds the app's own use cases: preview, 720p video, and minimize-latency photos.
- Power is the whole device, from the on-device power rails, recorded with Perfetto's `android.power` data source. Charging doesn't affect these readings.
- Each figure is the mean of two passes in opposite order, 15 s each.

| Setup                                       | Power    | vs. today | Process CPU (one core) | Camera fps |
| ------------------------------------------- | -------- | --------- | ---------------------- | ---------- |
| Today: preview + photo + video              | 2887 mW  |           | 17%                    | 29.7       |
| + ImageAnalysis 640×480, frames dropped     | 3167 mW  | +280 mW   | 30%                    | 29.8       |
| + ImageAnalysis 640×480, ML Kit 5/s         | 3300 mW  | +413 mW   | 38%                    | 29.7       |
| + ImageAnalysis 640×480, zxing 5/s          | 3311 mW  | +424 mW   | 28%                    | 29.8       |
| + ImageAnalysis 640×480, ML Kit every frame | 3476 mW  | +589 mW   | 64%                    | 29.8       |
| **PixelCopy of the viewfinder, ML Kit 5/s** | 2920 mW  | +33 mW    | 26%                    | 29.8       |
| ImageAnalysis, video bound only to record   | not kept |           | 32%                    | **15–16**  |

What the measurements showed:

- **A fourth use case doesn't fit directly.** On this phone, Preview + ImageCapture + VideoCapture + ImageAnalysis turns on CameraX stream sharing: one stream is copied with OpenGL to both preview and video.
  - The logs show `zslDisabled=true`, so zero-shutter-lag photos are off.
  - Most of the +280 mW is memory traffic, before any decoding.
  - CameraX's notes say stream sharing costs "an increase in latency and power consumption".
- **Binding video only when recording starts** dropped the session to 15 fps and added about 75 ms before recording started.
- **Detection was a tie.** Five checks a second, phone aimed at a whisp code on a monitor, 10 s per setup:

| Setup                           | Checks that found it | First found | Decode time (median) |
| ------------------------------- | -------------------- | ----------- | -------------------- |
| ImageAnalysis 640×480 + ML Kit  | 47 / 47              | 61 ms       | 17 ms                |
| PixelCopy + ML Kit              | 50 / 50              | 57 ms       | 7 ms                 |
| ImageAnalysis 640×480 + zxing   | 47 / 47              | 92 ms       | 5 ms                 |
| ImageAnalysis 1280×960 + ML Kit | 47 / 47              | 200 ms      | 25 ms                |

So the app (`ViewfinderCodes.kt`) works like this:

- It copies the viewfinder's SurfaceView at half size 5 times a second and reads the copy with ML Kit. It adds no camera stream and leaves photo and video capture as they were.
- It only runs while the camera page is in view, the app is in front, the camera is ready, and nothing is being reviewed or recorded.
- When more than one SurfaceView is showing (a video playing over the camera), it reads nothing.
- The viewfinder is CameraX's `PreviewView` (performance mode), as in the bench. `CameraXViewfinder` from camera-compose 1.7 draws into a child `SurfaceControl` under its SurfaceView, so PixelCopy of that SurfaceView returns `ERROR_SOURCE_NO_DATA`.

To rerun the measurements:

1. Build and install the bench: `./gradlew :camerabench:assembleRelease`, then `adb install -r -g camerabench/build/outputs/apk/release/camerabench-release.apk`.
2. Record power rails with `perfetto --txt -c - -o /data/misc/perfetto-traces/cambench.pftrace --background`, using `android_power_config { battery_poll_ms: 250 collect_power_rails: true }`.
3. Tap **Perf run**. Read the `CamBench` JSON lines from logcat; each has `windowStartNs` and `windowEndNs` in boot time to match against the trace.
4. **Detection run** is for aiming the phone at a code.

## Photos you took

On review, the photo itself is read once: Vision on iOS (Core Image on the Simulator, which has no Vision barcode detector), and ML Kit on Android. This also covers a code the live check missed.
