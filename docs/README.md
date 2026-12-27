# LibrePods documentation

Start with [feature availability](../README.md#feature-availability) to check
your platform and model. For setup, choose [Android](../android/README.md)
or [Linux](../linux/README.md).

## Using the app

| I want to… | Guide |
| --- | --- |
| Check my phone and AirPods | [Android versions and root requirements](../android/README.md#direct-bluetooth-compatibility) · [AirPods models](../android/README.md#supported-airpods) |
| Find my earbuds or case | [Nearby search and Find Devices](../android/README.md#find-airpods-nearby) |
| Use the Linux desktop app | [Build and connect](../linux/README.md#build-and-connect) · [Listening mode shortcuts](../linux/README.md#listening-mode-shortcuts) |
| Update both earbuds or just the case | [Check for updates and verify the installed versions](../android/README.md#airpods-firmware-updates) |
| Check charge cycles or request a full charge | [Battery Health](../android/README.md#battery-health) · [Temporary full charge](../android/README.md#temporary-full-charge) |
| Change what a squeeze or swipe does in one app | [Stem controls](stem-controls.md) · [App rules](stem-controls.md#app-rules) · [Camera shutter](stem-controls.md#camera-and-diagnostics) |
| Change how music responds when I speak | [Conversation Awareness](../android/README.md#conversation-awareness) |
| Compare or apply an audiogram | [Back up the original](../android/README.md#back-up-hearing-settings) · [Import an audiogram](../android/README.md#import-an-audiogram) |
| Compare tones in each ear | [Experimental Hearing Test and phone requirements](../android/README.md#hearing-test) |
| Check fit or read saved results | [Ear Tip Fit Test](../android/README.md#ear-tip-fit-test) · [AirPods diagnostics](../android/README.md#airpods-diagnostics) · [Room noise](../android/README.md#monitor-ambient-noise) |
| Monitor heart rate on Pro 3 | [Live readings, alerts and Health Connect](../android/README.md#heart-rate) |
| Use head tracking for playback | [Spatial audio and calibration](../android/README.md#spatial-audio) |
| Play music with a smaller receiver buffer | [Check AAC-ELD support](../android/AAC-ELD-XPOSED.md#what-you-need) · [Set up Game Mode](../android/GAME-MODE.md#direct-bluetooth-setup) |
| Recover distorted audio after switching devices | [Recovery controls](../android/GAME-MODE.md#if-the-switch-or-playback-fails) · [Compare playback reports](../android/README.md#investigate-a-playback-glitch) |
| Use the AirPods microphone during stereo playback | [Recorder and calls](../android/README.md#recorder-and-calls) · [Experimental call setup](../android/HQ-COMMUNICATION.md#set-up-a-call) |
| Inspect motion, stem pressure or ear contact | [Head Gestures](../android/README.md#airpods-controls) · [Live signals](../android/README.md#live-signals) |

## Development

- [Android builds and checks](../android/DEVELOPMENT.md) · [Interface guidelines](../android/DESIGN.md) · [Rendering checks](../android/UI-RENDERING.md)
- [Native encoder checks](../android/tools/native-owned-fdk-tests/README.md) · [Linux tests](../linux/README.md#run-the-tests)

## Understanding the protocol

Start with the [Android protocol reference](../android/PROTOCOL.md).
An AACP opcode identifies a message. A control identifier names a setting
inside a message. A sensor report ID belongs to a separately discovered
service. Check the enclosing protocol before looking up a number.

| Topic | Reference |
| --- | --- |
| Connection and identity | [AACP opcodes](opcodes.md) · [Device information](device-info.md) · [Pro 2 packet examples](AAP%20Definitions.md) |
| Settings and gestures | [Control IDs](control_commands.md) · [Stem dispatch](protocol/stems.md) · [Active host](../android/PROTOCOL.md#host-list-and-audio-ownership) · [Primary earbud](../android/PROTOCOL.md#primary-bud-and-coordinated-handover) |
| Case and firmware | [Battery advertisements](protocol/case.md#battery-advertisements) · [Model numbers and signing](protocol/case.md#firmware-families) · [Transfer order](protocol/case.md#asset-direction) |
| Hearing | [Fitting records and restore checks](protocol/hearing.md#backup-and-restore) · [Room noise](protocol/hearing.md#spl0-ambient-noise) · [Seal scores](protocol/hearing.md#acoustic-seal-check) |
| Sensors | [Discovery and forwarding](protocol/sensors.md) · [Motion and heart rate](protocol/sensors.md#motion-and-heart-rate) · [Shared sensor formats](../android/SENSOR-PROTOCOL.md) |
| Audio | [Encoder and packets](../android/AAC-ELD-XPOSED.md#codec-and-packet-reference) · [Buffer recovery](../android/GAME-MODE.md#returning-to-game-mode) · [Receiver reports](protocol/telemetry.md) |
| Find My | [Pro 1 and Pro 3 service check](protocol/find-my.md#check-the-earbud-service) · [Response formats](protocol/find-my.md#decode-saved-responses) · [Diagnostic reports](protocol/telemetry.md#find-my-diagnostic-rows) |

## Research and evidence

| Question | Observations and limits |
| --- | --- |
| Can the phone measure the sound reaching each ear? | [Hearing measurements and host comparisons](research/hearing.md) |
| Why do only some sensors appear? | [Pixel and Apple service discovery](research/sensors.md) |
| What does the iPhone do during Find My setup? | [Enrollment and case research](research/find-my.md) |
| How were the Pro 3 findings verified? | [9B47 research archive](airpods-pro3-9b47/README.md) · [Original evidence](airpods-pro3-9b47/evidence/README.md) |

The [evidence levels](airpods-pro3-9b47/README.md#evidence-levels)
distinguish live exchanges from firmware analysis and offline replay.
For example, parsing an Apple package verifies the image layout. Confirming
an update requires reading the active build from the device after reconnecting.
