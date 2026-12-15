# Simi Board

An Android whiteboard for landscape smart displays, written in Java and branded with the supplied Simi Valley Tech artwork. The app uses its own package, `tech.simivalley.board`.

## Build

Install JDK 17 and Android SDK platform 36, set `ANDROID_HOME`, then run:

```sh
./gradlew :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The app targets Android 14 and supports Android 7.0 and newer. Use a release signing key for distribution builds.

## Use on a smart display

- The drawing rail contains Pen, Marker, Select, Erase, Pan and Insert. Tap the active Pen tool or Width to choose a brush and change its size. Use the canvas menu in the footer to fit or zoom the page.
- Use **File** to open or save an editable `.simi` document, import a PDF as pages, or export a PDF or PNG. The app keeps an automatic local draft. A PDF import is rendered as page images with editable annotations above them.
- Use **Share** to send a PDF through an installed Android app or make a QR code for devices on the same network. The local download stays available while the QR dialog is open.
- In **Settings**, choose paper, grid, image background, ink palette, and touch behavior. Two-finger pan and pinch are available when multi-touch writing and pen-only mode are off. Touch hardware determines whether a physical pen reports stylus and eraser events.
- Choose a default provider under **Settings → Handwriting engine**. Simi Board saves the choice across restarts. Turn on **Convert handwriting to text** under **Writing and touch** to use the selected provider. Smart shapes recognize rough lines, rectangles, and ellipses.
- Google ML Kit downloads the selected language model the first time you enable it on a device with internet access. If the board is offline, Simi Board prompts for a connection and starts the download when the board reconnects. Recognition then runs on the device.
- The page counter opens page navigation, duplication, reordering, deletion, and clearing. Select objects to move, copy, resize, edit supported content, or delete them.

## MyScript handwriting setup

For a MyScript-enabled build, download the [US English recognition bundle for iink 4.6](https://download.myscript.com/iink/recognitionAssets_iink_4.6/myscript-iink-recognition-text-en_US.zip). Copy the archive's `recognition-assets/conf` and `recognition-assets/resources` directories into `app/src/main/assets/myscript/`, preserving their directory structure. Gradle fetches the SDK itself from MyScript's Maven repository.

To embed your app's certificate, place its binary bytes at `app/src/main/assets/myscript/certificate.bin` before running Gradle. The recognition assets and certificate are local build inputs and are excluded from version control.

On the board, open **Settings → Handwriting engine**, select **MyScript iink**, and turn on **Convert handwriting to text** under **Writing and touch**.

For a build without an embedded certificate or to replace a certificate on a device:

1. Register `tech.simivalley.board` as an Android application in the [MyScript on-device dashboard](https://license.myscript.com/).
2. Download the Android `MyCertificate.java` issued for that application and copy it to the board.
3. Open **Settings → Handwriting engine → Import MyScript certificate**. Choose the file, select **MyScript iink**, and enable **Convert handwriting to text** under **Writing and touch**.
4. Keep the board online for certificate activation. MyScript documents its activation and licensing requirements in the [on-device license guide](https://developer.myscript.com/support/on-device/on-device-license-management/).

This integration uses the MyScript iink 4.6.0 native SDK and its US English text recognition bundle. The imported certificate stays in private app storage. Selecting MyScript without a usable certificate keeps handwriting as ink. Google ML Kit continues to support the language options listed in its settings. MyScript's development terms cover evaluation and testing, with separate distribution terms available through [MyScript pricing](https://developer.myscript.com/pricing/).

## Hisense reference inspection

The original APK was copied from the connected panel and verified with the Android SDK signing tool. Its launcher label is Whiteboard, its Android package is `com.hisense.meetingboard`, and its version is `2.0.31.a9b8c594.20250728`. See [inspection notes](reference/README.md). The original APK, unpacked archive, and decoded metadata are kept as local reference files.

The package resources show tools for drawing and editing, page navigation, backgrounds, shape and text recognition, PDF and QR export, geometry tools, notes, and templates. Simi Board currently has its own editable file format and local network PDF delivery. Hisense-specific document compatibility, split writing workspaces, system-wide annotation, and the original cloud or collaborative note services require additional implementation.
