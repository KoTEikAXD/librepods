# LibrePods for Android

**[Download the signed APK](https://github.com/Ripthulhu/librepods/releases/latest/download/LibrePods.apk)**
· [Release notes and checksums](https://github.com/Ripthulhu/librepods/releases/latest)

[Connect](#installation) · [Find](#find-airpods-nearby) · [Models](#supported-airpods) · [Controls](#airpods-controls) · [Firmware](#airpods-firmware-updates) · [Battery Health](#battery-health) · [Heart rate](#heart-rate)

[Game Mode](#native-aac-eld-game-mode-and-spatial-audio) · [Head tracking](#spatial-audio) · [Microphone](#recorder-and-calls) · [Hearing](#hearing-settings) · [Diagnostics](#live-signals) · [Development](DEVELOPMENT.md)

**Android 13 is the minimum to install LibrePods.** For controls without
root, use Android 17 or a [supported Android 16 build](#direct-bluetooth-compatibility).
You can use the same APK across phone brands. Only [specific audio features](#native-aac-eld-game-mode-and-spatial-audio)
require a Pixel.

**Looking for an AirPods update?** Open **About → Firmware update** in
your AirPods settings. You can [check your model and update options](#airpods-firmware-updates)
before downloading a package. To update the LibrePods app itself, use the APK above.

## Installation

1. On Android 13 or later, download and open **LibrePods.apk**. If Android
   prompts you, allow installation from the app that opened the file.
2. Open LibrePods and grant **Nearby devices**. Allow notifications for
   background status. Display over other apps enables nearby pairing cards
   and the Dynamic Island.
3. Pair your AirPods in Android Bluetooth settings, then open them in
   LibrePods. You can also open the case near the phone and follow the pairing
   card. For a pair connected elsewhere, tap **Connect** to switch to this phone.

To **update LibrePods**, install the new APK over the old one.
Android requires the same signing certificate and an equal or higher version
code. If signatures differ, check which build you have before uninstalling.
Uninstalling deletes settings and any local hearing backup.

### Direct Bluetooth compatibility

Android uses separate Bluetooth connections for music and AirPods controls.
A [bug in older Android Bluetooth stacks](https://github.com/librepods-org/librepods/issues/487)
can prevent LibrePods from opening the control channel (Classic L2CAP).
You may still hear music even though the app cannot connect, change settings
or install firmware. The [compatibility check](core/src/main/kotlin/me/kavishdevar/librepods/core/bluetooth/RootlessSupport.kt)
runs during setup.

| Android version | Direct control without root |
| --- | --- |
| 17 or later | The app accepts builds from all manufacturers. |
| 16 | OnePlus with OxygenOS 16, Oppo with ColorOS 16, Realme with realme UI 7, and Google Pixels on Android 16 QPR3 with a `CP1A` build ID and the latest Google Play system update. |
| 13–15 and remaining 16 builds | Affected builds need root and the LibrePods Xposed module enabled for Bluetooth. |
| 12 or earlier | Below the app’s minimum of Android 13 (API 33). |

Check **Settings → About phone → Android version** for the build number
and Google Play system update. Install available updates first. Bypassing
the compatibility check only skips the warning. It cannot repair the
Bluetooth stack.

### What works without root

Once the control channel opens, you can read batteries and ear status,
rename the pair, use Quick Settings and the widget, change listening modes,
adjust Conversation Awareness and configure stem actions. Firmware checks,
notifications and supported [earbud and case updates](#airpods-firmware-updates)
need no extra root grant. Per-app rules need Accessibility access to
identify the foreground app.
Some [hearing controls](#hearing-settings) require a separate protected
Bluetooth connection and can be read-only.

### Bluetooth access with root or Shizuku

Open **Settings → Bluetooth access** for optional pairing and reconnection
help, automatic pause and resume, volume recovery and the [microphone recorder](#recorder-and-calls).
Choose one of the following options.

- On a rooted phone, choose root and grant LibrePods access. KernelSU users
  need **SU compatibility** and the LibrePods permission under Superuser.
- With Shizuku, start it using wireless debugging and authorize LibrePods.
  Start Shizuku again if it stops after a reboot.

Shizuku can run without root. It cannot fix the older Bluetooth bug, change
the phone’s Bluetooth identity or load the Pixel encoder.

### Two-device audio switching

On a rooted phone, **Settings → Advanced Options → Act as an Apple device**
can let the AirPods stay connected to two hosts and switch playback between
them. The option uses the root identity module on Android 17 or later, or
the Bluetooth-scoped Xposed module on older versions. Restart Bluetooth
after a change. Other Bluetooth accessories will briefly disconnect.

This feature is experimental. If one host is a Mac or iPad, connect it
first and then connect Android. Both hosts can stay connected while one
plays audio.

## Supported AirPods

LibrePods selects controls from the [model’s capabilities](core/src/main/kotlin/me/kavishdevar/librepods/core/devices/AirPods.kt)
and the reports it receives. The table shows examples. Support for controls
and [firmware installation](#airpods-firmware-updates) is tracked separately.

| Family | Available controls and readings |
| --- | --- |
| AirPods 1, 2 and 3 | Basic battery and wear information where reported. AirPods 3 adds head gestures. |
| AirPods 4 | Head gestures, Personalized Volume and sleep detection. The ANC model adds listening modes, Adaptive Audio, Conversation Awareness and stem settings. |
| AirPods 5, including Wireless Charging Case | Listening modes, Adaptive Audio, Conversation Awareness, stem settings, head gestures and sleep detection. |
| AirPods Pro | Noise Cancellation, Transparency and Off. |
| AirPods Pro 2 (Lightning and USB-C) and Pro 3 | Listening modes, Adaptive Audio, Conversation Awareness, stem settings, volume swipes and hearing controls. Pro 3 adds heart rate and Battery Health. |
| AirPods Max (Lightning and USB-C) and Max 2 | Listening modes. Max 2 also supports Adaptive Audio, Personalized Volume and Conversation Awareness. |

## Find AirPods nearby

Tap **Find** beside a saved pair. Walk
slowly and watch for more filled bars. The earbuds and case have separate
signals. For Pro 3 on 9B47, LibrePods automatically learns which case goes
with your earbuds while they’re connected and idle. **Your charging case**
can then show its own signal even when the buds disconnect. Open the lid to
wake a quiet case.

Find briefly connects to a recognized, broadcasting case to keep it
visible while you search. Turn on **Keep case discoverable** to continue
for up to 24 hours with Find closed. The timer starts on the first
matching signal. After it ends, the next opening starts another day if
the phone saw the paired earbuds report the lid closed and then open.
If Find asks you to reconnect both earbuds, it needs their Bluetooth
information to recognize those openings. Your phone needs to stay nearby with
Bluetooth and the LibrePods service running. This can use more case battery.
Turn the switch off to stop background renewals.

**Nearby Pro 3 case** means only the model matches. LibrePods hides this
reading if several cases are advertising setup. **Charging case** can also
use a battery broadcast matched to your saved pair. Nearby search works
without an Apple Account. Each reading expires after 15 seconds.

**Looking farther away?** Once you’ve [set up Find My with Apple](https://support.apple.com/en-us/102648),
tap **Find** next to your AirPods, then **Open Find Devices**. You can also
open [Find Devices](https://www.icloud.com/find) directly in a browser if
the pair isn’t saved in LibrePods. Sign in and select the pair. LibrePods
sends no device identifiers with the link.

Apple [limits some web features](https://support.apple.com/guide/airpods/find-your-airpods-dev8e8b93d71/web),
including playing a sound on the charging case. [Browser support varies
on Android](https://support.apple.com/en-us/118308).

## AirPods controls

Available controls depend on the pair, firmware and connection. The app
opens with the Apple theme. You can switch to Material in **Settings**.

| To change | Where to look |
| --- | --- |
| Listening modes | Open the AirPods tile. Choose its toggles in **Settings → Quick Settings**. If Off is missing, check **Off Listening Mode** in the AirPods settings. |
| Battery display | The Dynamic Island keeps each connected earbud’s charge visible between updates. A dash means that part has no current reading. The battery page marks saved readings **Last seen**. The notification and widget show live readings only. A reported 0% means empty. |
| Ear detection | Wear status works without a helper. Enable [Shizuku or root](#bluetooth-access-with-root-or-shizuku) to pause and resume the same player after reinsertion. Changing the audio route or disabling ear detection cancels the pending resume. |
| Stem actions | Under **Stem controls**, choose a side and a press pattern. On Pro 2 and Pro 3 with a saved fitting, choose **Toggle Hearing Aid** to switch it independently of Media Assist. Grant Accessibility access to override actions per app with **App rules**. |
| [Swipe scrolling](../docs/stem-controls.md#swipe-scrolling) | On Pro 3, set **Swipe action → Scroll screen** for a reading app and keep **Volume** as the default. Requires Accessibility access and an unlocked screen. |
| [Camera shutter](../docs/stem-controls.md#camera-and-diagnostics) | Pick a trigger and enable LibrePods Accessibility. Shutter control currently supports Pixel Camera. |
| Head Gestures | Open **Head Gestures → Test head gestures** to try a nod or shake. Grant Phone access for calls, then nod to answer or shake your head to decline. [Head tracking for audio](#spatial-audio) has separate setup. |

[Custom stem controls](PROTOCOL.md#stem-controls-without-media-playback)
work with playback paused. Calls and confirmed playback ownership by
another host suspend them. LibrePods reapplies saved controls on reconnect
or when the other bud takes over.

See the [stem control guide](../docs/stem-controls.md) for per-app defaults,
assistant shortcuts and troubleshooting.

### Conversation Awareness

On a direct connection, enable **Audio → Conversation Awareness** and open
**While speaking**. Choose **Pause Music** to leave media volume unchanged,
or set separate levels for the start of speech and the rest of the conversation.

**Relative volume** uses your volume when you begin speaking. With it off,
both levels are limits based on Android’s maximum volume. Zero means silence.
LibrePods checks that each volume step took effect and retries a missed
step once. If you adjust the volume yourself or switch outputs, the fade
stops. Speech that begins while LibrePods is repairing Bluetooth volume
or running an ear tip fit test will not pause your music afterward.

### Battery Health

On Pro 3, open **Battery Health** to see separate sections for the left
earbud, right earbud and case. **Charge level** shows the remaining charge. **Health reports**
can include charge cycles, reported capacity in mAh, recorded temperatures
and charging time. The case can also report time spent charging wirelessly.

Check the date of the latest report. Each component reports independently.
**Not reported yet** means the app has no value for that field. LibrePods
doesn't convert a capacity reading into a battery health percentage.

### Temporary full charge

On directly connected AirPods Pro 3 running 9B47 with Optimized Charge Limit
enabled, choose **Battery Health → Charging settings → Charge to Full Now**.
This [requests a four-hour exception](PROTOCOL.md#temporary-full-charge)
and preserves the limit. The screen shows the requested expiry. Open the
case near your phone for new battery readings. The case does not confirm
whether it accepted the request.

### Heart rate

Connect AirPods Pro 3 directly to this phone. Open **Heart Rate** and
tap the play button to start monitoring. LibrePods requests a reading
once per second. The first reading can take longer. Tap pause to stop,
even while waiting. Putting both buds in the case also stops monitoring.

- **Heart rate alert** starts monitoring if needed. Set the alert threshold
  and allow notifications. The slider changes the threshold in beats per minute.
- **Write heart rate to Health Connect** is optional. When you grant access,
  LibrePods sends new readings while monitoring. It cannot fill gaps left
  while the service was unavailable. Live viewing needs no Health Connect access.

## Native AAC-ELD, Game Mode and spatial audio

**The native AAC-ELD encoder and direct Game Mode currently work only on
up-to-date Google Pixels.** The tested setup uses a rooted Pixel 10 Pro XL
on Android 17 with current system and Google Play system updates. The
Bluetooth module must also match a supported build. Running Android 17
alone doesn't establish compatibility.

These features need [Xposed and the codec opt-in](AAC-ELD-XPOSED.md#what-you-need).
AAC-ELD is off by default. On a supported Pixel 10 Pro XL with AirPods Pro 3
on 9B47, the public APK lets you turn it on or off from [Hearing Test](#hearing-test).
After changing the setting or updating the Bluetooth module, restart Bluetooth
and reconnect the AirPods. Changes to `system_server` hooks require a phone restart.

1. With the microphone idle, start music through directly paired AirPods Pro 3.
   [Check that AAC-ELD is active](AAC-ELD-XPOSED.md#check-the-active-codec).
2. Open **AirPods settings → Audio → Game Mode**. Leave **Receiver target**
   at the default **60 ms** for the first check. This sets the requested
   receiver buffer. Total playback latency also includes the rest of the
   audio path.
3. Choose 15–60 ms for this pair. Lower settings can introduce glitches.
   **Automatic buffer adjustment** treats your setting as a minimum and
   can raise the request to 60 ms if the phone falls behind.

**Waiting for audio timing** means LibrePods needs a fresh report from the
current stream. If audio becomes distorted, turn Game Mode off to restore
normal buffering. If distortion persists during active AAC-ELD playback,
**Debug → Recover AAC-ELD audio** briefly restarts the stream. See
[Game Mode timing and recovery](GAME-MODE.md).

### Spatial audio

Fixed **Spatial Audio** needs a supported rooted Android 17 build with a
working spatializer and compatible media. **Head Tracking** also requires
AirPods Pro 3. Both work independently of the AAC-ELD encoder.

1. Select the AirPods as your audio output. Enable spatial audio in Android
   sound settings, then **Spatial Audio** in AirPods settings.
2. Pause music, wear both buds and open **Head Tracking**. Tap **Start**.
   Hold your phone still at eye level. Follow the prompts to look forward,
   lift your chin and return to level.
3. After setup, return to AirPods settings and turn on **Head Tracking**.
   Play compatible spatial audio. If the other AirPod becomes primary,
   the app may ask you to set up that side. Use **Recalibrate Head Tracking**
   if the fit changes.

**Sending head motion to Android** confirms motion delivery. Whether the
player uses that motion depends on the audio route. On firmware 9B47,
**New timestamps** shows how often sensor time advances. Repeated reports
can make the report rate higher.
The [Pixel Dolby decoder](app/src/main/cpp/spatial/README.md) is a separate
installation for that route.

### Recorder and calls

On AirPods 4, AirPods 5, AirPods Pro 2 or 3 and AirPods Max 2,
**Microphone → Recorder** can capture up to 60 seconds as a WAV file.
Grant microphone permission and connect [Shizuku or root](#bluetooth-access-with-root-or-shizuku)
when prompted. This recorder works independently of the Pixel encoder.

Calls use Android’s Bluetooth route by default. On up-to-date rooted Pixels
with the direct AAC-ELD setup, **Microphone Mode → High-Quality Calls** can keep
playback in stereo while the AirPods microphone is active. A short
two-way cellular call worked on the Pixel 10 Pro XL. Long calls and VoIP
still need testing. See the [call setup guide](HQ-COMMUNICATION.md).

## AirPods firmware updates

Connect the AirPods directly to Android and open **AirPods settings → About →
Firmware update → Check for firmware updates**. No additional root permission
is needed. Manage alerts under **Settings → About → Firmware update notifications**.

| Model | Firmware updates | Verification |
| --- | --- | --- |
| AirPods Pro 3 | Earbuds and case, including case signing | Installed and checked on hardware |
| AirPods Pro 2 (Lightning or USB-C) | Experimental earbud and case updates, including case signing | Apple packages checked offline |
| AirPods 4 (standard or ANC) | Experimental earbud and case updates | Apple packages checked offline |
| AirPods 5 (standard or Wireless Charging Case) | Experimental earbud and case updates | Apple packages checked offline |
| AirPods 1–3, AirPods Pro (1st generation), Max and Max 2 | Catalog check only | No install option |

For the six experimental variants, installation, case signing where required
and version readback still need testing on hardware. Seeing a catalog entry means LibrePods
can look up a build. The install options depend on the connected model
and the versions reported by the earbuds and case.
Check the [model and case numbers](https://support.apple.com/en-us/109525)
if a component is missing.

1. Pause playback, plug the case into power, put both buds inside and start
   with the lid open. Keep the case near the phone.
2. Choose **Install**. If only the case is behind, choose **Update charging
   case only**. If LibrePods hasn't seen the case version yet, choose
   **Check and update case if needed**. Case updates are experimental.
   Close the lid when prompted and leave it closed during transfer.
3. After the case accepts the install request, leave it powered with both buds
   inside for about 15 minutes. Open the lid, reconnect and tap **Read installed
   versions**. Check each component against the target. If the case still
   reports the old build, let it charge longer and check again before retrying.

LibrePods checks Apple’s catalog for your model. Once you choose to install,
it downloads the package from Apple and verifies its checksum, build and
model identifiers. For cases that require a signing ticket, LibrePods sends
the case identifiers, nonce hash and firmware measurements to Apple.
See the [case update protocol](../docs/protocol/case.md#firmware-families)
for the model checks and remaining hardware tests.

## Hearing settings

Availability of Custom Transparency, Loud Sound Reduction, Hearing Aid,
Media Assist and [Headphone Accommodations](PROTOCOL.md#headphone-accommodations)
depends on the model and [Bluetooth access](PROTOCOL.md#android-att-access)
for the current connection. Some settings may be read-only.

To use an existing result, [back up your fitting](#back-up-hearing-settings)
and [import an audiogram](#import-an-audiogram). The [room check](#monitor-ambient-noise)
measures background noise and the [fit test](#ear-tip-fit-test) checks the seal.
The [Hearing Test](#hearing-test) combines both checks with an optional tone comparison.

### Hearing Test

Open **AirPods Pro 3 → Hearing Health → Hearing Test** to compare tones in
each ear. This experimental test is uncalibrated. It cannot diagnose hearing
loss, produce a clinical audiogram or change your hearing profile.

**Playback requirements.** Use AirPods Pro 3 on firmware 9B47 and a rooted
Pixel 10 Pro XL on Android 17 with a supported Bluetooth build. Enable the
LibrePods Xposed module for Bluetooth. The test needs [AAC-ELD](AAC-ELD-XPOSED.md#what-you-need)
to verify the volume reported by the AirPods.

**AAC-ELD is off by default.** On **Bluetooth volume unavailable** or
**Before you begin**, turn on **Use AAC-ELD for Bluetooth audio**. This
setting also affects regular Bluetooth playback. It stays on after the test
until you turn it off. You can also change it in **LibrePods → Settings**
with the AirPods disconnected. After either change, pause audio, turn
Bluetooth off and back on, then reconnect the AirPods.

1. Wear both AirPods in a quiet place and select them as your media output.
   Pause playback, calls, microphone use, head tracking and heart rate.
   Turn off mono audio, center stereo balance and start with media volume
   between 9 and 16 out of 25.
2. Continue only if all three readiness statements apply, including being
   18 or older. LibrePods discards your answers. **Set up Do Not Disturb**
   is optional. Alarms can still sound.
3. Tap **Start 20-second check** to measure room noise, then **Play test sound**
   to check the fit. Both ear tips need a good seal.
4. Choose **Start left ear**, then **Start right ear** when prompted. Allow
   about 4–5 minutes per ear. Tap once per group of three tones, even if you
   hear just one. Wait through silence without tapping. Tap **Stop** at any time.

LibrePods sets media volume to 9/25 for the tones and tries to restore it
after each ear. Check the media slider if prompted. If the app cannot
confirm that hearing-test mode ended, keep playback paused and reconnect.

Results show estimated digital tone levels in dBFS and repeat checks for
five pitches. These levels cannot be used as hearing thresholds in dB HL.
To keep the estimates, copy **Estimates (CSV)** before leaving the screen.
The public APK records no audio and discards your tone responses when you
leave. The [fit check](#ear-tip-fit-test) has its own history.

### Ear Tip Fit Test

On Android 16 or newer, open your **AirPods Pro 3 → Hearing Health →
Ear Tip Fit Test**. The test supports firmware 9B47. The clip is included
in standard builds. No debug setting or hearing profile is needed.

1. Wear both AirPods, select them as the phone’s media output, and pause
   music, calls, microphone use, head tracking and heart rate.
2. Choose the tip size for each ear to compare sizes later. Leave a
   size **Unset** if you’re unsure. Labels apply to the next test only
   and start from the last saved selection.
3. In a quiet place, tap **Play test sound**. You can tap **Stop test**
   at any time. The music lasts up to six seconds. LibrePods temporarily
   sets media volume to half and restores it afterward on the same route.
   A manual volume change stops the test and keeps your new level.
4. Check each ear. If one says **Adjust fit**, reposition that AirPod or
   try another tip size, then tap **Test again**. **Compare with previous fit**
   shows the last two successful scores during the same session.

Open **Fit history** and choose **Left** or **Right**. Select a size to see
its median score, how often it sealed well, and changes since the first
good seal with that size. Tap a bar to see its relative change. **Both**
compares the two sides against an earlier good seal with the same sizes,
so equal changes on both sides cancel out. The app flags a repeated loose seal on one side
and falling scores over three test days. Try reseating before changing tips.
Repeated filters stay in the log but count only once per ear in comparisons.

The app saves up to 64 completed, confident tests per pair on this phone.
**Clear fit history** deletes these results and size labels. It leaves the
hearing profile and backup alone. Listening to music never starts a test.

The [seal score](../docs/protocol/hearing.md#acoustic-seal-check) measures
fit at low frequencies. A good seal is possible even with muffled audio.
After two consistent good fits with the same tip sizes, LibrePods can
suggest **Check the left speaker mesh** or **Check the right speaker mesh**
if one side changes across several higher frequencies. Reseat the tip
and test again. **Fit history → Both** marks the unusual reading and
any later return near baseline.

This experimental comparison cannot identify the cause of the change or
tell you how loud either ear sounds. Mesh hints are recalculated from the
last 64 tests, so an older comparison may disappear along with its reference.

### AirPods diagnostics

Open **Hearing Health → AirPods diagnostics → Read saved diagnostics**.
On Pro 3 with 9B47, this reads the [last hardware checks](../docs/protocol/hearing.md#saved-diagnostics)
without playing sound or changing hearing settings. For Pro 2 and AirPods 4
with ANC, only simulated replies have been tested.

On Pro 3 with 9B47, **In-case speaker check** requests a new measurement.
Take both AirPods out of your ears and pause audio, calls, microphone use,
head tracking and heart rate. Start the check with the buds on the table.
After confirmation, put both in the case, close the lid and leave it still
for 60 seconds. Take them out, reconnect and choose **Read new results**.

Each ear has a separate flag and score. A score of 0 is a valid reading.
It doesn’t establish that the mesh is clear. You can compare two
[in-case checks](../docs/protocol/hearing.md#compare-in-case-speaker-checks)
on this phone. Clearing a comparison cannot stop a queued check.

### Back up hearing settings

For AirPods Pro 3 running 9B47 with a saved fitting, connect directly to
this phone. Pause playback, calls, microphone use, head tracking and heart rate.

1. Choose **Hearing Aid → Back up hearing settings**. LibrePods saves the
   original once in a plain binary file in app storage. **Clearing storage
   or uninstalling LibrePods deletes it.**
2. Reconnect and choose **Compare with AirPods** to read the current settings
   without changing them.
3. If you want to restore the saved settings, review the differences first.
   Take both buds out of your ears and keep them connected outside the case.
   Choose **Restore from backup**. Reconnect and compare again afterward,
   especially if interrupted.

The [backup](PROTOCOL.md#hearing-profile-backup) covers the fitting and
adjustments, Custom Transparency, Hearing Aid, the shared assistance setting,
call and media flags, and reported curves. Check the screen for stem gain
availability. Enrollment and regional support are checks only. Hidden curves
and Apple Health history are outside the backup.

### Import an audiogram

Open **Hearing Aid → Import audiogram**. Choose a PDF or JSON file, enter
values manually or try the example. **Compare with AirPods** shows the
current values in parentheses when available. LibrePods reads the file
locally and discards the draft on close. The example is always read-only.

On AirPods Pro 3 running 9B47 with Hearing Aid already set up, you can
replace the thresholds without changing adjustments or turning on Hearing Aid.

1. Review the left and right columns, including any noise or estimate markers.
   Pause playback, calls, microphone use, head tracking and heart rate.
2. Choose **Check profile and back up**. LibrePods reads both ears again.
   Matching results need no write. The original backup stays intact.
3. If you want the change, take both AirPods out of your ears and keep them
   connected outside the case. Choose **Apply to AirPods**. LibrePods verifies
   a backup on this phone before writing and checks the full profile afterward.
4. To undo, use **Hearing Aid → Before last import → Compare with AirPods**
   and review the differences before restoring. This separate backup covers
   the latest import only. If verification was interrupted, reconnect and
   compare before trying again.

Use the **original hearing test PDF from Apple Health** (up to 1 MiB).
LibrePods reads the eight plotted points in each ear on the first page
and checks them against the printed whole-dB labels. A dagger (†) marks
points where Apple flagged background noise. If the chart layout differs,
the file is a scan, or a password is required, use manual entry or JSON.

**Edit AirPods hearing thresholds** is a separate live editor for fitted
profiles. It accepts signed values from −10 through 90 dB HL. Tapping
**Done** or leaving a changed field sends that edit to the buds. If a
restore needs verification, reconnect and compare before editing.

<details>
<summary>Audiogram JSON format and example</summary>

Use UTF-8 JSON up to 64 KiB. Each ear requires numeric thresholds from −10
through 90 dB HL at 250, 500, 1000, 2000, 4000 and 8000 Hz. The preview
estimates missing 3000 or 6000 Hz points by averaging the adjacent values
in that ear and marks each estimate with an asterisk.

```json
{
  "unit": "dB HL",
  "left": {"250": -5, "500": 5, "1000": 10, "2000": 15, "4000": 30, "8000": 25},
  "right": {"250": 10, "500": 15, "1000": 15, "2000": 20, "3000": 25, "4000": 35, "8000": 45}
}
```

</details>

## Live signals

On a direct connection, turn on **Settings → Advanced Options → Enable debug
mode**. Open your AirPods settings and choose **debug → Live signals**.
The following checks were developed with AirPods Pro 3 on 9B47.

| Tab | What to look for |
| --- | --- |
| Playback | Mark listening problems and compare reports from the AirPods. |
| In-ear | **Follow wear events** requests a detailed reading after insertion or removal. It stops when you leave the tab. |
| Stem sensors | See which sensors the current AirPod offered. The 15-second raw test is available only with a verified pair of sensor services. |
| Noise | Check how the room changes across eight frequency bands without playing tones. |
| Context | Compare when speech, wear and other messages arrive. The meaning of the separate Multimodal Context flag is still unknown. |

If **Stem sensors** shows five services, ordinary stem controls can still
work. The [optional discovery sequence](../docs/protocol/sensors.md#fresh-classic-connections)
has exposed 20 services on a fresh idle connection. Automatic discovery
defaults to off. Disabling it stops future attempts. There is no verified
undo command for Fast Connect itself.

### Investigate a playback glitch

1. In **Playback**, enable **Keep diagnostic records** before starting music.
2. Tap **Hitch**, **Distortion** or **Silence** when you hear it. If the run
   sounds clean, tap **Clean** before pausing.
3. Pause and wait for Bluetooth playback to stop. The AirPods can send a
   report after the music ends. Repeat with the same pair and audio route
   to compare a clean run with a faulty one.

The [comparison](../docs/protocol/telemetry.md#collect-comparable-runs) covers
whole listening sessions. A missing report tells you nothing about whether
a glitch occurred. **Listening insights** shows separate reports for noise
control, Personalized Volume and Conversation Awareness when available.

LibrePods records no sound during this check. Turning off **Keep diagnostic
records** clears the in-memory history. Review exported JSON before sharing
it because raw records can include device identifiers.

### Check the Find My service

With AirPods Pro 1 or Pro 3 connected and audio idle, choose **Find →
How to set up Find My → Check Find My service**. The same check is in
**Debug → Audio diagnostics**. If recording is enabled there, select
**Find My** first. The [read-only check](../docs/protocol/find-my.md#check-the-earbud-service)
compares the earbuds’ Bluetooth entries with the expected list. It works
with recording off. The case and Apple Account remain unverified.

### Compare an existing Find My registration

Connect AirPods Pro 3 and open **Debug → Audio diagnostics**. Select
**Find My** if recording is on. **Find AirPods on iCloud.com** opens
Apple’s Find Devices in your browser. LibrePods has no access to the
account or devices you see there.

**Compare saved report** [checks both buds and the case](../docs/protocol/find-my.md#compare-an-existing-registration)
against a LibrePods registration report. A match confirms that the
records agree with the reported serials. It cannot prove ownership or
physical case presence. LibrePods cannot retrieve those records by signing
in on iCloud.com.

### Read Find My history

Turn on **Keep diagnostic records** in **Playback**, then open
**View reports and export → Find My**. A [9B47 report](../docs/protocol/telemetry.md#find-my-diagnostic-rows)
can show past pairing status and daily case counts for pairing attempts,
searches, ranging sessions and sounds. These records may be old. They
cannot identify an account or confirm current pairing. The phone’s
ultra-wideband hardware check cannot tell you whether it can range with
the case. Viewing history starts no tracking and plays no sounds.

### Monitor ambient noise

The **Noise** tab starts by listening for [ambient noise reports](PROTOCOL.md#spl0-ambient-noise).
For the 20-second check, wear both buds and pause playback, calls, microphone
use, head tracking and heart rate. It temporarily enters hearing-test mode,
which may change how your surroundings sound. It plays no tones.

Allow about five seconds for the first room estimate. Stay on the screen for
the final mode and profile checks. The room estimate clears if readings stop.
This check measures room noise only. The [Hearing Test](#hearing-test)
uses a separate step for tones.

## Development builds

See [Android development](DEVELOPMENT.md) for build requirements, signing
and checks. The [protocol reference](PROTOCOL.md) covers Bluetooth messages
and verification rules.
