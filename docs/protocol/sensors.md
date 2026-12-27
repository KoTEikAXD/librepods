# Pro 3 sensors and service discovery

[Android protocol reference](../../android/PROTOCOL.md) · [Motion wire formats](../../android/SENSOR-PROTOCOL.md) · [9B47 stem input](../airpods-pro3-9b47/stem-input.md)

Use ordinary `0x19` for [classified Android actions](../../android/PROTOCOL.md#stem-controls-without-media-playback).
The WX catalog lists sensor providers. A catalog, an acknowledged feature
change and a flowing stream of input reports are separate observations.

## Discovery

**Live signals → Stem sensors** counts distinct service addresses on the
current connection. An ordinary Pixel connection can advertise five services
in groups of one, two and two. A 13-list replay across nine Pixel captures
found nine type 1 and four type 3 catalogs. Both can carry descriptors.
Require matching `drvcomm` and `neorelay` identities, the same location
and the reviewed HID descriptors. A location does not identify an ear.

A primary change invalidates both bindings and readings even when addresses
repeat. Discard any partial WX frame from the previous primary. A first
valid role after an unknown role labels the current catalog and preserves
its partial frame. Swap start (`47`/`48`) blocks stem requests until completion
(`49`/`4A`) or a valid changed role (`08`). With the viewer open and audio
idle, request a fresh catalog once after 500 ms if the providers have not
already arrived. **Reconnect controls** repeats ordinary setup without
Fast Connect. A failed settings restore requires a full reconnect.

### Optional connection sequence

On a direct Pro 3 / 9B47 connection, the standard retry and Fast Connect
trial reopen only the controls. Both require idle sensors, calls and mic.
Playback can be paused or steady from the same phone, with matching
Android route, AirPods media source and active local player. The raw
test and ordinary post-swap control reconnect still require paused audio.

| Step | Operation |
| --- | --- |
| 1 | Retire the existing control socket. Wait one second. Open the temporary socket and require positive service-4 acceptance. Capabilities alone are insufficient. |
| 2 | About 250 ms after acceptance, leave the setup slot empty for standard retry. For the approved Fast Connect trial send exactly `04 00 04 00 45 00` once. |
| 3 | Hold for one second, close only that socket, wait a **separate** second and open a fresh control socket. Require fresh acceptance. |
| 4 | After about 250 ms announce D7. At 200 ms intervals request notifications, capabilities, then all WX descriptors. Do not send `45` again. |
| 5 | Wait for the first descriptor burst plus 1.2 s, or 45 s if none arrives. Resume ordinary clock, host options, hold settings and remaining initialization. Continue accepting late descriptors. |

These delays are host policy. The [Probe comparison](../airpods-pro3-9b47/capture-findings.md#progress-from-five-services-to-raw-input)
observed first descriptors 48 ms to 34.3 s after the query. Four primed
runs yielded 20 services. An ordinary control reconnect yielded five.
Fast Connect has **no verified undo** and cannot guarantee a larger catalog.
The sequence leaves raw forwarding off.

### Fresh Classic connections

**Automatic stem discovery** defaults off per pair. Enabling it sends
nothing immediately. After an observed Classic disconnect, LibrePods
gets one opportunity when it first tries to open the controls. A saved
Pro 3 / 9B47 identity suffices while live metadata is pending. Conflicting
reports, busy audio, calls, microphone use, active sensors or setup failure
can consume that opportunity without a write. Neither a BLE disconnect nor a control
reopen qualifies. If Android omits the transport, LibrePods requires a
previous control session and confirmation that Classic is down. A missed
disconnect or process restart falls back to ordinary setup. Turning the
option off prevents future automatic sends.

**Check on next Bluetooth connection** arms a one-shot diagnostic on that
pair for two minutes. It has the same idle requirement, consumes failed
attempts and cannot survive process death. Closing audio profiles alone
can leave Classic connected.

Both options use the ordinary control socket. After requesting service 4,
LibrePods waits 200 ms, then allows up to one more second for explicit
acceptance. A capabilities report alone cannot authorize `45`. The app
sends source features (`4D`), optional Fast Connect (`45`), the notification
filter (`0F`) and a capability request (`01 00 08`). It then announces the
[selected source device](../../android/PROTOCOL.md#host-identity-experiments)
(`24`, iPhone by default) unless the user chose Off.
A primary change or expired request blocks `45`. Ordinary setup can repeat
after a later write fails, but the app attempts `45` only on the first pass.
The manual comparison also checks the previous primary on its temporary
socket. A changed or lost `08` role cancels the attempt even if neither
bud sent a swap notification.

Android can take longer than 250 ms to report audio state during a route
change. For each fresh-link check, if the app's own idle result arrives
after that deadline, it takes one new reading. A busy result, a failed
query or a second stale result still blocks Fast Connect. The app checks
Android playback and recordings before taking the socket writer lock.
Under the lock it rechecks local state and the age of the call-state
reading. A change visible only to Android during that wait can go undetected.

Settings load independently of the sensor list. Count distinct services
across successive WX reports and check the stem pair separately. If only
five services appear, the manual **Try Fast Connect** action still offers
the [two-socket comparison](#optional-connection-sequence) with separate confirmation.
LibrePods never runs that fallback automatically.

### How Apple signals Fast Connect

iOS uses two distinct setup paths. A full service list has appeared on
a fresh, idle Pixel link. A second query may repeat the same services.
Count unique descriptors and bind to the current provider. No live comparison
isolates the effect of a single command. Leave the persistent `stdymode`
feature untouched because the original state cannot be reliably read back.

See the [Pixel observations](../research/sensors.md#pixel-service-discovery),
[iOS ordering](../research/sensors.md#how-apple-signals-fast-connect) and
[Mac captures](../research/sensors.md#mac-profile-setup-and-the-hearing-meter).

## Forwarding and input

Check the full u16 LE WX body length. Repeated field-7 inputs can accompany
a single SET or GET reply (field 9 or 11). One 169-byte capture contained
four inputs and the driver `82 01` GET result. Only the matching feature
reply can confirm an operation.

The [15-second test](../../android/core/src/main/kotlin/me/kavishdevar/librepods/core/bluetooth/aacp/StemProbe.kt) requires
fresh firmware identity, an idle route and the verified provider pair.
Read original settings, confirm edits by readback and enable driver
feature `82` last. Attempt to restore changed settings on exit. Allow
one attempt per connection. A Pixel run received 1,902 reports and
verified restoration. Losing the connection or changing providers can
prevent that check.

[StemReports](../../android/core/src/main/kotlin/me/kavishdevar/librepods/core/bluetooth/aacp/StemReports.kt) accepts reviewed
type-3 relay input. The viewer keeps up to 120 readings per signed series
while open. A gap represents missing data. For classified events, accept
only 20-byte `D1` records from the bound relay. Ignore native `01` copies
and adjacent duplicates. Byte 10 gives press/release (1/2). With no edge,
byte 11 gives single, double, hold, triple, swipe up or swipe down (1–6).
Double and triple await live confirmation. The last 12 events are local
diagnostics and never dispatch controls.

## In-ear detection

Ordinary `06` wear reports describe both buds in primary/secondary order.
Count repeats even without changes. A [D9 classifier read](../airpods-pro3-9b47/ied-diagnostics.md#reading-the-active-provider-in-librepods)
samples the **current primary**. A primary change clears that reading.
The Pixel checks distinguished In ear, Checking for ear contact and On a
surface with raw forwarding off.

**Live signals → In-ear** starts passive. Count field-7 records, those
addressed to the bound provider and those matching the verified 28-byte
format separately. WX types 1 and 3 qualify. Feature replies cannot
increase spontaneous-input counts. **Check forwarding** performs a single
driver-feature `82` GET without writing.

**Follow wear events** groups ordinary reports after 300 ms of quiet.
An idle viewer can request D9 at most once per second. Events expire
after two seconds. There is no periodic poll or retry without a new event.
Label replies separately. A mode change resets the observation. Closing
the tab, backgrounding or losing the connection cancels follow mode.
The Pixel saw ordinary wear notices without spontaneous detailed inputs.

## Motion and heart rate

Ordinary AirPods 3 (A2564/A2565) use RemoteHID `0x00000800` with a matching
XML declaration. Pro 3 uses SensorDataWX. Packed WX log types 5 and 7
require the current motion provider and a validated 56-byte layout. Type
7 needs one packed stream entry.

On Pro 3 firmware 9B47, both the 56- and 58-byte reports carry a little-endian
16-bit source counter at bytes 54-55, counting from report ID 1 at byte 0.
The long form adds two zero bytes. LibrePods currently exposes the counter
only for the long form. In 549 archived short reports (type 7, byte 9 = 6),
all 548 counter steps matched the inner clock at +12 (u64 LE, microseconds)
within 201 µs of 5 ms per tick. The counter advances before downsampling,
so steps greater than one do not establish packet loss.

Clock conversion can leave the outer timestamp at +1 (u64 LE, nanoseconds)
zero while the inner clock advances. Keep the inner clock and counter for
diagnostics only. Duplicate, missing and backwards outer timestamps cannot
increase the fresh rate. A static pose can still be fresh. Reset comparisons
on session, primary or provider changes.

Pro 3 calibration follows pair, firmware, physical primary and the opaque
second role byte. Secondary Connected and Quickdisconnect changes alone
can reuse the mounting basis. Live motion still checks the entire role
and session. Conflicting prior profiles require recalibration. The
[motion interval](../../android/SENSOR-PROTOCOL.md#ownership-and-lifecycle)
affects motion requests only.

### Heart rate on Android

For directly connected AirPods Pro 3, the app requests one reading per
second. A pending request has no live heart rate. Only a current sample
can activate monitoring. The [Health Connect writer](../../android/app/src/main/kotlin/me/kavishdevar/librepods/services/HeartRateExport.kt)
requires permission and rechecks the connection, session and sample before
insertion. It skips the initial snapshot and never queues a backlog.

For heart rate, discovered RTBuddy bindings take precedence over legacy
IDs 19, 20 and 84. Activation service IDs are distinct from report IDs.
If another sensor takes a motion or heart-rate address, stop using that
address immediately. A delayed Stop could reach the new sensor. A fresh
matching descriptor can restore the binding. Suppress guesses at a retired
address for the rest of the session.

WX field 6 remains partly understood. For motion and heart rate, LibrePods
only retires addresses explicitly named by length-delimited `08 <id>`
entries in type 1 or 3 reports. The stem test takes the more conservative
step of retiring its whole provider pair on any field 6 change.

## Multimodal Context

| Opcode | Observed shape | Interpretation |
| --- | --- | --- |
| `0x52` | u16 LE length plus opaque bytes. The viewer recognizes `03 00 02 01 xx` with `xx` = 0 or 1. | Tahoe forwards context to accessory observers. The flag's meaning is unresolved. |
| `0x55` | Version 1, length 1 as u16 LE and a byte. `01 01 00 19` idle, `01 01 00 32` during playback. | Sensor Streaming Config. Tahoe's `BTAccessoryManagerGetSensorStreamingFrequency` reads that byte. The values 25/50 do not establish measured Hz. |

Keep unknown shapes opaque. Neither message changes playback, sensor
subscriptions, receiver buffers or RTP timing. Adaptive Volume is `0x4C`.
Display the reported setting, requested interval, received rate and fresh
poses separately.

The [Context timeline](../../android/core/src/main/kotlin/me/kavishdevar/librepods/core/bluetooth/aacp/ContextTimeline.kt)
groups speech stages, wear, role, mode, the preference and manual markers.
A primary change clears the preceding stage. CSV includes elapsed times
and numeric values for up to 128 events.

The [captured timings](../research/sensors.md#context-timing) show an
association with conversation stages on one host. The flag's meaning is unresolved.
