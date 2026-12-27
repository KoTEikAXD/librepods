# Stem controls

In Android, open your AirPods settings and choose **Stem controls**.
Some models offer hold and call settings only.

## Everyday assignments

Choose **Left** or **Right**, then **Single press**, **Double press**, or **Triple press**.
Choose a media action, the assistant, listening-mode cycling or **Do nothing**.
Supported models also offer two shortcuts, available globally or in **App rules**.

- **Toggle Conversation Awareness** uses the latest valid report or a newer pending
  request so repeated presses alternate correctly.
- **Toggle Hearing Aid** uses an existing fitting on AirPods Pro 2 or Pro 3.
  Turning it on selects Transparency. Media Assist and the saved fitting stay unchanged.
  Turn off Custom Transparency before enabling Hearing Aid. If the AirPods apply
  the change silently, the next press uses the last successful toggle on this
  connection. A new reading from the AirPods takes precedence.

If a saved Hearing Aid or Conversation Awareness shortcut is unsupported
on this model, the app keeps the assignment. That press uses its normal
media action. A supported shortcut on the other ear still works.

**Press & swipe settings** controls timing and volume swipes. Hold actions
and in-call controls keep their own settings. Custom actions need a live
control connection and pause during calls. They can work with playback
paused or audio routed to another output.

### Two connected devices

When LibrePods can identify both hosts, custom controls follow the last device the
AirPods reported playing media. Pausing keeps Play with that device. Connecting a
second device alone leaves the controls in place. If the other device takes over,
LibrePods releases its shortcuts and reapplies them when this phone plays again.

Android often hides the phone's Bluetooth address. In that case LibrePods needs a
matching handoff message and media report to identify the other host. It cannot
choose a player from the device list alone. This changes only delegated shortcuts.
The AirPods still route native media controls, which need a separate two-device test.

## Digital assistant

The assistant assignment uses the assistant selected in Android's **Default apps → Digital
assistant app** settings. Choose **None** to leave the assistant unassigned. For Gemini, Google's setup instructions
identify the **Google app** as the Android default assistant, even when Gemini supplies the
assistant experience.

For a stem press while another app is open, grant LibrePods Accessibility
access or **Display over other apps**. The selected assistant handles its own
microphone permission. Android can accept the request without displaying the
assistant, and the assistant may have less context than when opened with the
system gesture. [Check the launch requirements](protocol/stems.md#assistant-dispatch)
if the shortcut only works from LibrePods.

## App rules

Open **App rules → Add app**, search for an app in the current Android
profile and choose its overrides.

Each app can override the six left/right click assignments and the swipe behavior.

| Choice | Behavior |
| --- | --- |
| Use default | Follow the corresponding global preference, including later changes to it. |
| A media action marked AirPods default | Explicitly use the ordinary AirPods media action even if the global preference is custom. |
| Another action | Use it only while this app is in the foreground. |

Selecting an app or opening its detail page does not create a rule. The first explicit
override creates one. Resetting every override to **Use default** removes it. An existing
rule can also be removed from its detail page. Missing apps remain removable.

Allow Accessibility access for foreground app recognition. If the service
is unavailable, global assignments apply. A rule can run with music paused.

## Swipe scrolling

Choose **Swipe action → Scroll screen** globally, or set it in an app rule while keeping
global swipes set to **Volume**. This experimental feature requires **AirPods Pro 3**,
LibrePods Accessibility access and an unlocked screen.

Swipe **up** toward the top of the content or **down** to move farther down.
Either stem works. An app-specific **Volume** override restores ordinary volume swipes even
when the global preference is scrolling.

If scrolling does nothing, check which app is in front and whether two
scrollable panes are competing. LibrePods leaves ambiguous screens alone.
See [how scrolling works](protocol/stems.md#android-control) for the action
selection and fallback rules.

## Camera and diagnostics

**Camera shutter** exposes Pixel Camera, trigger selection, and accessibility setup when
needed. A ready camera shutter temporarily takes priority over the matching app-specific
press. Other assignments remain in effect. See [Pixel Camera evidence](pixel-camera-accessibility.md)
for the tested versions.

Camera status and explicit capture/export tools live under **Debug → Camera diagnostics**.
Audio diagnostics are also under Debug. Enable debug mode in app settings to access them.
Opening the ordinary stem menus neither captures diagnostics nor changes settings.
