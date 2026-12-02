# Auto Clicker (Android)

Standalone Android app. It has its own local SQLite database. It does not depend on any other app.

## Build the APK

1. Install **Android Studio** (Hedgehog or newer). In SDK Manager install **Android SDK Platform 34** and **Build Tools 34**.
2. Open the `AutoClicker` folder in Android Studio and wait for Gradle sync.
   Android Studio creates the Gradle wrapper automatically if it is missing.
3. Menu: **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
   The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

Command line (after the wrapper exists): `./gradlew assembleDebug`

## Install and first use

1. Install the APK on the phone (allow "install unknown apps" if asked).
2. Open **Auto Clicker** and tap **Grant overlay permission**. Allow "Display over other apps".
3. Tap **Enable accessibility service**, open **Auto Clicker** in the list, and turn it on.
   This lets the app perform taps. It does not read other apps' content.
4. Return and tap **Start floating panel**. Accept the screen-capture prompt.
   The app goes to the background and the floating panel appears.

### Recording a target (floating panel)

- **Scan**: captures the screen and runs OCR. Every detected text line is outlined.
- **Select**: opens the outlined screen. Tap a button/text, or drag a rectangle over any area.
- **Record**: same as Select, with the name box focused. Type a name (optional) and tap **Save target**.
  - Tapping text saves a *text target*. It is re-found by its text on every run.
  - Dragging or tapping empty space saves an *area target* at fixed coordinates.
- Tap **Close** to return to the panel.

### Auto click

- **▶ Start**: runs every enabled target in order, each cycle.
- **⏸ Pause**: pauses and resumes.
- **■ Stop**: stops immediately.

Settings in the app:
- **Clicks per target per cycle**: how many times each target is tapped in one cycle.
- **Interval (ms)**: delay between clicks and between targets.
- **Repeat cycles**: how many full cycles to run. `0` means forever.

Targets can be enabled/disabled or deleted in the **Saved targets** list.

### Text commands (floating panel)

Type in the command box and tap **Run**:

- `open Email`: takes a screenshot, finds the text "Email" on screen and taps it. It retries up to 4 times, about 1.2 s apart.
- `close`: taps a visible **Close**, **Done**, **Cancel**, **X** or **×** button. If none is visible, it does nothing.

Text must match what is on screen exactly (case does not matter). OCR is Latin only.

## Limitations (please read)

- OCR is **Latin / English only** (ML Kit Latin model). Bengali text will not be recognised.
- Icon-only buttons have no text, so use an **area target** for them. Area targets assume the screen layout does not change.
- Text targets need the same text to be visible on screen when the cycle runs.
- Screen rotation is not handled. Record and run in the same orientation.
- Screen capture asks permission again every time the panel is started (Android requirement).
- Some apps (banking, DRM video, secure screens) block screenshots or gestures and will not work.
- Use only in apps where automation is allowed by their terms.

## Project layout

```
app/src/main/java/com/autoclicker/app/
  MainActivity.kt              setup screen, settings, saved-target list
  ControlService.kt            floating panel, capture, OCR, selection overlay, auto-click loop
  ClickAccessibilityService.kt performs taps via dispatchGesture
  SelectionView.kt             draws OCR boxes, handles tap/drag selection
  TargetDb.kt                  local SQLite database for targets
  Models.kt                    OcrItem, Target, preference keys
```
