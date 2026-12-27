# Nearby search and Find My verification

LibrePods can read [Find My diagnostic reports](telemetry.md#find-my-diagnostic-rows)
and open Find Devices for AirPods already on your Apple Account. **LibrePods cannot enroll
AirPods in Find My.** Apple describes setup by pairing
with a [signed-in iPhone or iPad](https://support.apple.com/en-us/102648).
If AirPods are linked to a different account, [the previous owner has to
remove them](https://support.apple.com/en-us/102620).

The [host findings](../research/find-my.md) come from iOS build 24A446. Firmware replay
confirmed the same five Bluetooth entries on the original Pro (6F21)
and Pro 3 (9B47). Saved Mac service lists also match on Pro 3 firmware
9A348 and 9B47. Full enrollment remains unverified on hardware.

## Find a paired device nearby

The **Find** button on a saved pair works before Apple Account setup.
It listens to the existing Bluetooth scan while the sheet is in the
foreground. Opening it does not connect audio or start another scan.
The AirPods meter uses recognized proximity reports for that pair.
An earbud can report a case percentage without receiving a separate
case signal on the phone. Find distinguishes three Pro 3 readings.

* **Your charging case** uses a saved component match. Only a setup
  advertiser matching that case can supply this reading, even if a different
  Pro 3 case is closer. A matched battery record can also update it.
* **Charging case** requires a [battery report](case.md#battery-advertisements)
  matched to exactly one saved pair. Once seen, this source takes priority
  for the rest of the search, even if its signal expires.
* **Nearby Pro 3 case** uses [setup service data](case.md#case-setup-broadcast)
  when the case is advertising after a lid opening. This identifies a model
  only. If more than one advertiser is visible in the last 15 seconds,
  Find hides the strength. It discards this comparison when Find closes.

### How the case is identified

On Pro 3 firmware 9B47, the last step of the idle settings refresh can
read the accessory group. An open Find sheet can pick up a late device
identity. If playback or another operation is busy, the visible sheet
rechecks readiness every two seconds until the lookup can start. Leaving
the sheet stops the wait. Both use the same guard. Once a match is cached there is no
repeat lookup. Otherwise LibrePods can try once per control session on
the existing Classic ATT connection. The app does not open a new socket,
change subscriptions or start Apple Account enrollment.

1. Require live Information (`1D`), a stable primary bud, room for the
   complete response (MTU ≥ 128), and the expected five FD44 declarations.
2. Discover the value handle of `4F860001-943B-49EF-BED4-2F730304427A`.
   Write the framed group query `01 0B 01` with response. Wait for the
   write acknowledgement, then one 119-byte ATT indication on that
   handle. Confirm receipt with `1E`. A timeout disables another group
   request on that bearer. Unrelated settings reads remain usable.
3. Check the framing byte `01`, response `0C 01`, count 3, three 28-byte
   rows and a cleared fourth slot. Use each row’s explicit part ID and
   transport. Compare the 20-byte padded serials to the left, right and
   primary strings in the live Information packet. The six address bytes
   in the case row are in display order. Discard results from a replaced
   connection, changed primary or handoff.
4. Save two local SHA-256 fingerprints in the existing device cache, one
   over the three serials and one binding the radio address to those parts.
   The group response and raw case address are omitted. Changing a component
   or leaving the supported firmware invalidates the match. The address
   comparison is a proximity hint only. It cannot establish ownership.

In saved Mac exchanges the case address in the group response `010C`
matched the address of the setup advertiser in all 13 distinct captures
that contained both. The Mac enabled indications first. A 9B47 firmware
replay reached ATT submission with the descriptor still zero. MTU 127
gave a fragment while 128 allowed the complete response.

The direct query also worked on a Pixel 10 Pro XL with Pro 3 on 9B47.
All three serials matched, and 55 setup readings matched the case address
in 25 seconds. With the lid closed and the earbuds disconnected, 24
more readings matched in 15 seconds while the earbud meter expired.
The Find sheet remained open when the saved pair reconnected.

On a Pixel 10 Pro XL with Pro 3 (9B47), a 60-second run with the
earbuds disconnected delivered 107 setup readings to Find. The earbud
and encrypted case counters stayed at zero. These are UI updates after
rate limiting. They do not measure the case's advertising interval.
With the earbuds reconnected and left in place, moving only the closed,
empty case from several metres away to about 20 cm from the phone moved
the case reading from −58…−54 to −38…−32 dBm. The earbuds stayed between
−43 and −38 dBm. Advertising was already active at the start of the check.
The [setup signal typically lasts about ten minutes from opening](case.md#case-setup-broadcast).
An active Bluetooth LE connection to the case can temporarily hide the
signal. In two Mac recordings, the beacon returned about a tenth of a
second after disconnect.

The two meters track Android scan timestamps separately. A new reception
of an unchanged case payload can update its signal strength while the
battery observation keeps its original age. A batched measurement taken
before opening Find cannot start either meter.

Each meter displays received signal strength in dBm. More filled bars
mean a stronger signal. Orientation and obstacles affect the reading,
so LibrePods cannot give a distance or direction. Each reading expires
15 seconds after Android observed the advertisement. Cached battery
readings never populate either meter. An empty meter does not establish
that a part is out of range.

### Keeping a case visible during a longer search

While Find is visible, LibrePods tries to keep **Your charging case**
discoverable. It briefly connects over Bluetooth LE on the first fresh,
connectable setup signal, then again every eight minutes if the case
remains nearby. It requests disconnection as soon as each link opens.
This gives the [ten-minute setup timer](case.md#case-setup-broadcast)
two minutes of margin. Only a new advertisement can update the meter.
If the case has already stopped broadcasting, this cannot wake it.

* The saved AirPods must still be bonded. The setup advertiser must match
  their Pro 3 component record on 9B47, be unbonded itself and be distinct
  from every saved device. A model match or a battery reading never suffices.
* Music can keep playing. Calls, microphone use, pairing and AirPods
  updates defer attempts. Find rechecks on a new report after two seconds.
  A connection times out after four seconds. After a failed attempt,
  Find waits a minute before trying again. Every attempt needs a matching
  setup signal observed within the last two seconds.
* Find requests no services, writes no characteristics and does not ask
  to pair. Leaving Find cancels the sheet's pending connection. Returning
  preserves the renewal deadline and requires a new signal. The live
  matched meter keeps the screen awake only while visible.

### Keeping a case discoverable with Find closed

**Keep case discoverable** is off by default. It appears only for a
case matched to that pair. Enabling it lets the existing LibrePods service
use the same filtered scan and renewal schedule as the meter. It does
not keep the display on in the background.

1. The first fresh, connectable setup advertisement matching the saved
   case starts a 24-hour window. Find shows the local end date and time.
   The phone saves the elapsed-time deadline and boot count. Service
   restarts on the same boot keep the original deadline even after a clock
   correction. After a reboot, LibrePods uses the saved local end time
   to recover the remaining time. Repeated signals, short
   connections and lid openings during the day do not extend it.
2. At expiry, the app stops background renewals. The case may continue
   advertising until its own timer runs out. The next fresh lid opening
   reported by the paired earbuds arms a new day. A setup advertisement
   alone cannot renew an expired day. The phone needs to receive the
   transition from closed to open and then a matching setup signal. A
   repeated open report after a service restart does not count. An empty
   case can be missed if neither bud reports the opening. The first day
   works with a verified case identity alone. Automatic rearming needs
   both proximity keys. If either is missing, Find requests the pair once
   more on that control connection and explains how to reconnect.
3. Switch this option off to cancel the background search. Find still
   works while open. If the phone missed the opening, toggle the option
   off and on while the case is broadcasting to arm a new search.

The phone must remain in range with Bluetooth and the LibrePods service
running. A missed renewal can let the case go quiet before the day ends.
Repeated connections can increase battery use. The setting controls when
LibrePods tries to connect. It cannot guarantee 24 hours of reception.

**Open Find Devices** opens [Apple’s website](https://www.icloud.com/find)
without passing an identifier. Local reception and the service check
below cannot verify what is registered on an Apple Account.

## Check the earbud service

The original AirPods Pro support the [Find My network](https://support.apple.com/en-us/102648).
Their case lacks the [Precision Finding available on Pro 2 and Pro 3](https://support.apple.com/guide/airpods/find-your-airpods-dev8e8b93d71/web).

With [AirPods Pro 1 or Pro 3](https://support.apple.com/en-us/109525)
connected, pause playback and microphone use. Open **Debug → Audio
diagnostics → Check Find My service**. If recording is already enabled,
select **Find My** first. Recording is optional.

The check lists service and characteristic declarations on the current
Bluetooth Classic connection. It leaves pairing and account settings
alone. A primary earbud change invalidates the result even if the
connection stays open. The Pro 3 case uses a separate connection.

| Result | What we learned on this connection |
| --- | --- |
| All five entries visible | The advertised entries and properties match the firmware on both models. |
| Pairing entry visible | The entry the iPhone looks for matches. The rest of the list differs. |
| Service without entries | No characteristics were listed. Check again once discovery settles. |
| Service visible | The app could not confirm a unique matching pairing entry. |
| Service absent | The earbuds did not list the service on this connection. |
| Busy or unavailable | The check could not finish. Retry once the earbud controls are connected and idle. |

Even a complete match leaves ownership unknown. The iPhone looks for
service `FD44` and characteristic `4F860001-943B-49EF-BED4-2F730304427A`.
All five characteristics advertise Write and Indicate. LibrePods does
not write to them or subscribe to indications during this check.

## Compare an existing registration

With **AirPods Pro 3** connected, open **Debug → Audio diagnostics**.
Select **Find My** first if diagnostic recording is on. Neither option
requires root, microphone access or recording.

* **Find AirPods on iCloud.com** opens [Find Devices](https://www.icloud.com/find)
  in the browser. The browser does not pass sign-in details, serials or a
  registration result back to LibrePods.
* **Compare saved report** reads a LibrePods registration report (.json).
  The [example](../../android/app/src/test/resources/findmy/owner.json)
  uses synthetic identifiers. The [private build](../../android/tools/findmy-registration/README.md)
  can also read a decoded registration snapshot using the rustpush schema
  directly in LibrePods. Neither format contains an Apple Account session.

The [native owner reader](../../android/tools/findmy-registration/README.md#apple-account-and-cloudkit)
can compare a single matching group when a trusted rustpush item client
is present in the same process. It requires an authorized personal
Apple Account and access to the protected fields. A developer container
is unnecessary. The Android builds currently lack an interactive
rustpush sign-in and device trust provider, so this action stays hidden.

| What the app shows | Interpretation |
| --- | --- |
| Match | The reported serial agrees with that role in the group. The paired entry links to a member that points back to the same group. |
| Missing information | A serial, entry, member or group link is missing. |
| Mismatch | Identifiers conflict, entries are ambiguous or a reported part differs. An older file can disagree after replacing a bud. |
| Unpaired, locked or unknown | The group reports that state or the adapter could not establish the part’s role. This does not identify an owner. |
| Find My network in report | The group's saved setting. All three links can match with the network off. |

The case row compares the primary serial reported by the earbuds. It
cannot establish that the physical case is present. The report contains
serials and record IDs. Keep the file private. The phone retains only
the result while the check is open and clears it on a disconnect,
primary-bud change or replacement. The comparison does not add the
report to diagnostic history.

An existing registration has no new save receipt. The [reader](../../android/core/src/main/kotlin/me/kavishdevar/librepods/core/bluetooth/findmy/FindMyRegistration.kt)
therefore checks the links in one snapshot. A file can be old or edited.
Even three matches cannot establish current Apple Account ownership,
authenticate a saved file or confirm that location updates are working. The
[post-save check](#verify-the-group-and-its-members) separately requires
the save reply and fresh observations.

For iPhone enrollment and standalone case behavior, see the
[host research](../research/find-my.md#what-the-iphone-checks). The following
decoders use saved responses. They cannot enroll AirPods from Android.

## Decode saved responses

These [offline decoders](../../android/core/src/main/kotlin/me/kavishdevar/librepods/core/bluetooth/findmy)
expect one complete command after reassembly. Neither sends a request.
The sizes below include the two-byte little-endian response code.

| Response | Size | What the decoder preserves |
| --- | ---: | --- |
| Find My version (`080D`) | 6 bytes | Revision, minor and 16-bit little-endian major. |
| Group listing (`010C`) compared with `040A` | 115 bytes + 88 bytes | Per-part serial comparison on A3064 9B47. No serials or addresses in the result. |
| Network ID verification V2 (`040A`) | 88 bytes | Network ID result, reported beacon count and populated slot indices with status. |

**Group listing.** After the command and count, each of four 28-byte
rows holds a 20-byte serial, six address bytes, a part ID and a transport
byte. iOS takes the declared prefix. On A3064 the writer declares three
even when a serial is blank. LibrePods requires three distinct, nonempty
serial fields, distinct known IDs and the expected transports for this
comparison. It ignores the padding row. It compares all 20 bytes in place
against the corresponding verification slot. A mismatch warrants checking
the two captures for a stale or replaced part. It cannot identify an owner.

**Verification.** Unlike the group listing, the verification response has
no per-row ID. It uses the original position, including holes.
V2 reports the network ID result independently from the status of each
part. A match can coexist with an unpaired part. After the two header
fields, the decoder visits all four 21-byte slots even when the reported
count is lower. It checks each status, drops slots whose 20-byte serial
field is empty, and discards all serials. It preserves sparse indices
and flags a count mismatch. A network ID mismatch can return no parts.
The selective repair path uses serials marked explicitly unpaired.
An unknown status gives no such evidence.

The reporting bud can use cached peer and case state. The case's paired
and paired-but-disabled values both become paired here. The case's
separate `0228` response includes physical presence flags for the coupled
buds. Neither report establishes that the case is enrolled and online.

## Verify the group and its members

On iOS 24A446 the group and member record constructors use the same
current-user `BeaconStore` zone. The save path queues changes on the
private database of the same container named by rustpush. Each record
has its own UUID. The iPhone processes the two types independently.

| Record | Evidence to compare |
| --- | --- |
| `BeaconGroup` | Its encrypted `beaconMap` links the serial of each paired part to the member record's UUID. |
| `MasterBeaconRecord` | Its encrypted `groupIdentifier` can link back to the group UUID. A missing link leaves that relationship unconfirmed. |

For Pro 3, check one group and three distinct members. A name, a sharing
circle or a device-list entry cannot substitute for either direction of
the link. The [rustpush member model](https://github.com/OpenBubbles/rustpush/blob/b3c96c23e1aae78d1229ebaccb12027624f1eaff/src/findmy.rs#L409-L430)
omits the group link, and its sync loop skips the group record type.

The [offline comparison](../../android/core/src/main/kotlin/me/kavishdevar/librepods/core/bluetooth/findmy/FindMyReadback.kt)
uses temporary references in place of identifiers. Supply a new attempt
for each account, pairing or set of physical parts. Compare the final save
reply against a separate owner read of the group and all three members.
Each read must start after the save reply. Group and member responses may
arrive in either order. Never combine partial groups across attempts.

The result describes consistency of the supplied evidence only. Its source
and timing must come from an authorized client. A cache entry, shared item
or save response alone leaves the result unconfirmed. This is a conservative
diagnostic rule. The iPhone's local completion check is less strict.

See [interrupted setup](../research/find-my.md#how-to-handle-an-interrupted-setup)
for the remaining iPhone recovery questions.
