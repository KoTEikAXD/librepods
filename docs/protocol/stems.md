# Android stem dispatch

[Stem setup](../stem-controls.md) · [Control session and playback ownership](../../android/PROTOCOL.md#stem-controls-without-media-playback) · [Gesture captures](../airpods-pro3-9b47/capture-findings.md)

## App rules

The picker queries launcher activities in the current Android profile using
the manifest’s `MAIN`/`LAUNCHER` visibility declaration. It does not request
`QUERY_ALL_PACKAGES`.

LibrePods accessibility access supplies the actual foreground package. Rules match that
package exactly. When the service is unavailable, the global assignments apply. A foreground
change invalidates the previous execution snapshot before a replacement mapping can run.
The service also rechecks the captured package, action, device, socket, control session,
peer ownership and call/audio-mode state immediately before execution. Media playback and
media-output routing are not prerequisites.

## Assistant dispatch

Honor Android’s selected assistant, including **None**. For an activity, send
an explicit `ACTION_ASSIST`. For a voice service, wait for the internal
transparent activity to reach the foreground and call `Activity.showAssist()`.
Close it after handoff or timeout. Never issue a second launch after acceptance.

Background starts require either an active LibrePods accessibility service
or permission to display over other apps. Foreground testing can work without
either. The selected assistant handles microphone permission.

Keep one bounded, single-use request in memory. Recheck the device, socket,
control session, captured settings, ownership, call state and assistant
selection. Keep the original app rule while the launch activity is visible.
Discard stale or replaced requests. Successful dispatch alone cannot establish
that the selected assistant appeared, listened or completed the command.
The current Pixel and assistant version still need a device check.

See the Android and Google guides for the
[assistant role](https://developer.android.com/reference/androidx/core/role/RoleManagerCompat#ROLE_ASSISTANT),
[foreground assistant API](https://developer.android.com/reference/android/app/Activity#showAssist(android.os.Bundle)),
[background activity eligibility](https://developer.android.com/guide/components/activities/secure-bal),
and [Gemini's default-assistant setup](https://support.google.com/gemini/answer/14554984?hl=en).

## Swipe scrolling

### Accessory control

Use classified `0x0019` directions (`03` up, `04` down) and ear IDs
(`01` left, `02` right) with Button Send. See
[the firmware and capture findings](../airpods-pro3-9b47/evidence/implementation-opportunities/gestures/FINDINGS.md)
and [capture findings](../airpods-pro3-9b47/capture-findings.md).

One session owner coordinates both control words.

- Enter scrolling by clearing the selective `0x39` mask, then requesting Button Send
  `0x05 = 1`. The resulting host policy contains both swipe directions and every press/hold
  action on both buds, including native media/listening-mode fallbacks.
- Leave by requesting `0x05 = 0` before restoring the current composed `0x39` policy.
  Any nonzero value, including `2`, enables Button Send.
- Establish a Pro 3 baseline of `0x05 = 0` on a fresh accepted connection to clear a possible
  request left by an interrupted process. Do not assume firmware resets the value on reconnect.
- Retain successful wire fields across a partial failure, publish no partial execution plan,
  and retry the latest context with the original socket/session. Accepted-service disconnect
  attempts native restoration before closing. Peer-initiated service closure preserves the
  existing close-response-only behavior.

A completed send confirms local transport only. Captures demonstrate
directional delivery and bypass of native dispatch in the tested modes.

### Android control

The active app and window must still match when the scroll executes. LibrePods searches a
bounded set of top-level scroll viewports, preserving sibling panes. This avoids traversing
every off-screen item in a long list or web page. It prefers a focused viewport, then the
largest visible viewport. Leave equally ranked regions alone.

Directional scroll/page semantics are preferred. Generic forward/backward semantics are used
only for known vertical content. When a complete search finds no semantic scroll action, a
single vertical touch gesture stays inside the same foreground window. Disabled, hidden,
foreign, ambiguous, or stale targets do not trigger this fallback. A rejected semantic action
does not cause a second scroll attempt. Screen content is not retained.

See the Android guides for
[scroll actions](https://developer.android.com/reference/android/view/accessibility/AccessibilityNodeInfo.AccessibilityAction)
and [gesture dispatch](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#dispatchGesture(android.accessibilityservice.GestureDescription,android.accessibilityservice.AccessibilityService.GestureResultCallback,android.os.Handler)).
