# Find My enrollment and case research

[Android nearby search](../../android/README.md#find-airpods-nearby) · [Service checks and saved reports](../protocol/find-my.md) · [Case protocol](../protocol/case.md)

These notes describe host behavior on iOS build 24A446, firmware observations
and open questions. Android enrollment and case ranging remain unverified.

## What the iPhone checks

There are three questions a host has to answer independently.

* **Can this account pair the accessory?** The iPhone evaluates eligibility
  and runs a pairing lock check. Bluetooth bonding and access to AirPods
  sensor services tell us nothing about the result.
* **Does this account have the right group?** The owner store can create a
  group, reuse one or update its members. An accessory may say every part
  is paired while the local owner group is missing or still pending.
* **Which parts are ready?** The host can verify a group match and still have
  to pair one or more parts again. Apple also documents
  [incomplete setup when only one AirPod pairs](https://support.apple.com/en-us/104960).

## From initiation to completion

The iPhone's `FindMyPairing` framework coordinates setup. The system service
`searchpartyd` implements the AirPods steps. The table follows the grouped
path through `AirPodsPairingExecutor`. Some branches skip individual steps.

| Step | Evidence in the iPhone code | Limit of that evidence |
| --- | --- | --- |
| Initiate | Select the pairing specification and prepare the accessory connection. | Classic and standalone Low Energy paths differ. |
| Check the pairing lock | Call `PairingValidator.validateRequest`. | A connection alone cannot establish eligibility. |
| Create the record | Generate an owned beacon record and attach it to an existing or new group. | Classic can skip record creation here. Standalone has a separate path. |
| Send completion | Split the command to fit the characteristic and submit each fragment. | A Bluetooth write response cannot confirm account enrollment. |
| Acknowledge when required | Call `PairingValidator.ack`. | Standalone can skip this step. The framework can continue after some acknowledgment errors. |

The name `writeWithoutResponse` in the Find My framework can be misleading.
The concrete Bluetooth implementation checks the Write property (0x08)
and passes write type 0, [with response](https://developer.apple.com/documentation/corebluetooth/cbcharacteristicwritetype/withresponse).
This matches the advertised properties (0x28). The accessory's application
reply and the validator acknowledgment are separate steps. We have yet
to confirm the packets on a live iPhone connection.

The framework records initiation, finalization and successful pairing as
separate milestones. It can forward a result to the UI before the daemon
has finished checking the local Bluetooth pairing. Preserve the evidence
for each milestone when investigating incomplete setup.

### Standalone case pairing

The iPhone has a path for pairing a case separately from the owner's
Find My group. That distinction matters for the
[charging sound switch](../protocol/case.md#direct-charging-chime-control).

On iOS 27.0.1 (24A446), when `managedCBPeripheral` is enabled,
`searchpartyd` can select standalone pairing if there is no primary Apple
Account. It can also select it for an existing group with the Find My
network off. In the group lookup, a missing group defaults to network on.
The choice is stored in `AudioAccessory.standalonePairing`.

1. The AirPods coordinator can skip the Classic accessory step and
   proceed to Low Energy pairing. The executor checks the transport of
   the **matching part**. A standalone LE case still goes through
   `PairingValidator.validateRequest`. A missing request fails that step.
2. The Pro 3 case product ID `0x2029` selects `BAAPairingValidator`.
   At this validation step, standalone skips the primary account lookup
   and omits the obfuscated phone number.
   The client selects `FMNAccountType.none` when resolving the service
   address. The request keeps the `w2Accessory` classification.
3. The iPhone supplies its own device description and attempts host
   attestation through Apple's DeviceIdentity framework. If attestation
   fails, the client can still attempt validation. Failure to create the
   underlying request stops the check.
4. Both modes wait for Apple's response. HTTP 200 alone is insufficient.
   The client decodes the response, checks server time and uses the result
   during signature verification before sending finalization to the case.
5. Standalone skips the ordinary owner-group lookup, can generate a local
   standalone beacon record and can skip the final acknowledgment. The
   case still checks the result of its own pairing operation. Even an
   unsuccessful operation can send a Bluetooth reply.

The iPhone code supports a signed-out attempt. We haven't observed a
completed signed-out setup or verified that Apple accepts a Pixel as the
host. LibrePods does not provision the case. To verify sound access,
reconnect to the identified case and read its mute flag over an encrypted
link. An advertisement, bond or pairing reply alone cannot confirm it.

#### What changes when the iPhone is signed out

The iPhone uses account information at two different points on build
`24A446`. During pairing initialization, the AirPods code can use the
phone's own serial number if it can't obtain the account identifier.
Later, the standalone validator leaves the optional phone number empty.
The three fields for the host serial and chip identifiers come from the
pairing context independently. A signed-out request can still identify
the host device.

The BAA check's JSON encoder has 14 unconditional and 10 conditional
fields. They cover the current session, accessory identity and proof,
part relationships, version information and host identifiers. The
client also prepares a device description, time and language separately.
The Classic earbud check has the same field count but different proof
and phone-number handling. The later acknowledgment has its own model.
These counts describe the code, not a captured request.

| Value | Meaning | Evidence |
|---|---|---|
| PnP revision `1` | Bluetooth Device Information for the Pro 3 case | [Pixel read](../protocol/case.md#direct-charging-chime-control) |
| `9B47` | AirPods firmware release | Package and earbud metadata |
| `2.0.0` | Find My version used for the default BAA protocol choice | 9B47 case firmware replay, unconfirmed on the live link |
| `1.0.0` | Version label inside the BAA validation body | Constant in the iPhone encoder |

LibrePods can match a nearby case to the pair and check its public
Bluetooth attributes. The saved match, firmware update ticket and
Bluetooth identity setting supply neither the current case's pairing
proof nor an Apple decision for that session.

### Account validation

On the account-backed path, both Pro 3 validators use the system account
store. The check looks up a masked identifier and uses the `w2Accessory`
account type in the networking framework. Each validator handles a
pairing lock response and a separate acknowledgment
response. The check can consult server time and verify a signature.

The check distinguishes a link to a different Apple Account, a request
that isn't allowed, and a setup attempt pending or completed on another
device. An unavailable account, a missing response or a local group lookup
failure cannot establish that someone else owns the AirPods.

### How rustpush accesses existing items

The [OpenBubbles maintainer](https://github.com/OpenBubbles/rustpush/issues/18#issuecomment-3313608913)
reported shipping Find My item tracking on Android. The implementation
reuses the [account, trust and encryption support built for Messages in iCloud](https://github.com/OpenBubbles/rustpush/issues/18#issuecomment-3313681268).
Apple's [container entitlement rules](https://developer.apple.com/documentation/cloudkit/ckcontainer)
describe apps using its SDK. Rustpush implements its own network client.
Client code can show what it requests and checks. Apple's server policy
for granting access remains unknown.

| Stage | What the reviewed rustpush code establishes |
| --- | --- |
| Sign-in | [Login and second-factor states](https://github.com/OpenBubbles/apple-private-apis/blob/b8598d2c1656ae73fbe0f1be1b18222ea7cadb0a/icloud-auth/src/client.rs#L172-L181) are separate from [service access](https://github.com/OpenBubbles/rustpush/blob/b3c96c23e1aae78d1229ebaccb12027624f1eaff/src/auth.rs#L54-L94). |
| Container | [Initialization](https://github.com/OpenBubbles/rustpush/blob/b3c96c23e1aae78d1229ebaccb12027624f1eaff/src/icloud/cloudkit.rs#L1311-L1343) resolves the account's CloudKit user ID for this container. The client caches the result. It contains no accessory ownership decision. |
| Database | [Record operations](https://github.com/OpenBubbles/rustpush/blob/b3c96c23e1aae78d1229ebaccb12027624f1eaff/src/icloud/cloudkit.rs#L2031-L2077) use separate CloudKit service authorization. An accepted request can still return errors for individual operations. |
| Protected data | [Item sync](https://github.com/OpenBubbles/rustpush/blob/b3c96c23e1aae78d1229ebaccb12027624f1eaff/src/findmy.rs#L807-L856) uses the current user's private `BeaconStore` zone. Reading its protected fields also depends on Keychain and Protected Cloud Storage. |

The [rename operation](https://github.com/OpenBubbles/rustpush/blob/b3c96c23e1aae78d1229ebaccb12027624f1eaff/src/findmy.rs#L1361-L1379)
updates an existing naming record. [Accepting a share](https://github.com/OpenBubbles/rustpush/blob/b3c96c23e1aae78d1229ebaccb12027624f1eaff/src/findmy.rs#L1059-L1097)
updates a sharing relationship. Neither operation performs the AirPods
pairing check above. The reviewed client lacks both AirPods validators
and the [group comparison](../protocol/find-my.md#verify-the-group-and-its-members). Apple describes [first setup on an iPhone
or iPad](https://support.apple.com/en-us/102648) and [partial pairing](https://support.apple.com/en-us/104960).

**Do not use `sync_items(false)` for a read-only check.** The flag controls
share handling. The [zone setup helper](https://github.com/OpenBubbles/rustpush/blob/b3c96c23e1aae78d1229ebaccb12027624f1eaff/src/icloud/cloudkit.rs#L1432-L1492)
can create a missing or previously deleted zone. The [item list](https://github.com/OpenBubbles/rustpush/blob/b3c96c23e1aae78d1229ebaccb12027624f1eaff/src/findmy.rs#L889-L957)
also omits a newly encountered beacon if there is no corresponding naming
record in the batch. The client can save its new sync position after
skipping a record. Adding a group decoder later requires a fresh read of
the group and members, since unchanged records may be absent from the
next incremental sync.

## Which pairing path the iPhone selects

The iPhone chooses a Bluetooth provider and a validator for each product.
These are normalized product IDs in the iOS factory. ACRT and BAA are
validator names in that code.

| Part | Product ID | Provider | Validator |
| --- | --- | --- | --- |
| Original AirPods Pro earbuds | `200E` | Classic | ACRT, selected from product configuration |
| AirPods Pro 2 earbuds, both variants | `2014`, `2024` | Classic | ACRT, selected from product configuration |
| AirPods Pro 3 and AirPods 4 ANC earbuds | `2027`, `201B` | Classic | ACRT 1.1 supplied explicitly |
| AirPods Pro 2 and Pro 3 cases | `2015`, `2018`, `2029` | Scannable | BAA |

The original Pro has no named case entry in this factory. Its Classic
path requires both address fields. Without an explicit revision, the
traced caller supplies no firmware version and takes the first sorted
firmware configuration when available. The encryption field selects
ACRT 1.0 or 1.1, with 1.0 as the fallback. The actual original Pro
configuration is still unknown. The firmware label alone cannot settle it.

For the Pro 3 case the default BAA selector checks the complete Find My
version. An exact match to `2.0.0` selects BAA 2.0. A missing or different
version selects 1.0. An explicit specification can override the default.
The 9B47 case firmware returned `00 00 02 00` in an offline replay.
The iPhone decodes this as revision 0, minor 0 and major 2, which meets
the 2.0.0 condition if the host receives that metadata. A live selection
has yet to be verified.

## How the iPhone identifies each part

On Pro 3 firmware 9B47 the earbud image for A3064 supplies the same IDs
in the group listing and the network ID verification response. Changing
the reporting bud preserves the order. The local earbud's pairing data
also identifies it as 0 or 1.

| Part | Explicit group ID | Group transport byte | Verification slot |
| --- | ---: | --- | ---: |
| Left bud | 0 | 0 · Bluetooth Classic | 0 |
| Right bud | 1 | 0 · Bluetooth Classic | 1 |
| Charging case | 2 | 1 · Bluetooth Low Energy | 2 |

These are different fields with the same values on this build. The iPhone
uses the serial to look up membership. For a stored part ID it can look up
`partIdentifier` in the product's `layoutTemplate` and interpret `partType`.
That role takes precedence over the fallback for IDs 0, 1 and 2. Other
products can use the same response format for a different layout.

The iPhone creates a group with its own identifier. Each listed serial
starts **unpaired**, even though the group's Find My network switch starts
enabled. When a member's record is ready, the host checks its pairing time
and looks up that serial's part information. A successful association
records the member's identifier and marks just that serial paired. Listing
the case therefore leaves its own association outstanding.

The Classic coordinator can finish its part while Low Energy pairing is
still pending. It can also defer completion when pairing the buds fails
and a group is available. The code has a case-specific path and accounts
for situations where no Low Energy part needs pairing. There is no evidence
of a universal left → right → case sequence.

The V2 verification path keeps the group relationship separate from the
status of individual parts. It can request a local pairing check, initial
pairing, pairing both buds again or repairing selected parts. Keep unknown
parts unknown. The Swift state numbers are internal to iOS and cannot be
used as Bluetooth field values.

## How to handle an interrupted setup

The owner store checks for a primary Apple Account. On the cloud path
the host submits a CloudKit modification, validates the returned group
record and requests a local save. An empty result cannot confirm success.
A local-only path can also reach the caller's completion handler.

The subsequent pending check looks up a **local** group by group Bluetooth
address. Missing or unreadable data, including before first unlock, leaves
setup pending. With the network enabled, any unpaired or locked member
keeps it pending. With the network disabled this particular check looks
only for unpaired Low Energy members. An empty member map can pass either
check. Confirm expected part coverage separately. This check provides no
independent readback from Apple.

* When an existing group has a [record conflict](https://developer.apple.com/documentation/cloudkit/ckerror/code/serverrecordchanged?language=objc),
  the traced update path rereads the local group by UUID, reattaches the
  member and tries once more. This retry applies to the record update only.
  Whether a separate cloud sync has refreshed that file is unknown.
* The traced creation path waits up to 60 seconds for the member and
  separately up to 60 seconds for the group save. These are local waits.
  An explicit group failure can trigger an attempt to unpair the new
  record. The timeout branch throws without entering that cleanup block.
  A separate interruption path calls an undo method that returns immediately
  in this build. Check which records survived before deciding what to retry.
* A daily success counter can coexist with a disabled case or an older
  unpair reason. Treat those readings as history. They cannot confirm
  the account, group, current case state or either bud.

The missing integration for LibrePods is an owner-authorized way to validate
setup, save and read back the Apple Account group, and verify the current
parts. Until those results are available, LibrePods shows the diagnostic
history without reporting the AirPods as enrolled.

## What Bluetooth discovery can establish

The eight inspected 9B47 headphone packages declare five characteristics
under service `0xFD44`. On Pro 3 the startup registration path gives each
one [properties](https://developer.android.com/reference/android/bluetooth/BluetoothGattCharacteristic)
`0x28` (write and indicate). None has the ordinary read bit. Discovery
alone gives no pairing result. A reply to a request would need separate
validation. These declarations describe the headphones, and say nothing
about which services the case exposes on a live connection.

## Case ranging on Android

The Pro 3 case's 9B47 controller accepts channels 5 and 9 with preamble
indexes 9 through 12. Its first and later preambles can match, so the
single index in [Android's complex channel](https://developer.android.com/reference/android/ranging/uwb/UwbComplexChannel)
can describe that subset. Check [runtime capabilities](https://developer.android.com/reference/android/ranging/uwb/UwbRangingCapabilities)
before assuming a phone supports a particular combination.

The ordinary case path checks for a target at least four Bluetooth
connection events ahead. Zero still arms that check. Its scheduler
then backs up by enough whole events to cover 90 ms. At a 7.5 ms interval
it subtracts 12 events, so passing the first check alone can leave a
callback in the past. This lead time says nothing about ranging latency.

In an offline replay the case prepared a 23-byte opening frame with
a sequence number, a short source address and no information elements.
The [public Android 13 FiRa receiver](<https://android.googlesource.com/kernel/google-modules/uwb/+/d030aa0d4a7f0f3b31b0d2801ada36a69d438ae5/mac/fira_frame.c#362>)
requires the opposite choices on all three fields. This header would
fail its check if transmitted unchanged. The final radio frame and
the current Pixel receiver still need independent verification.
Earlier ranging counts cannot establish a working session.

## Charging-case sound research

The production locator experiment was removed. Its Windows tests produced
no audible playback. The normal case sound preference is independent.
Retained fixtures identify vendor `004C`, source 1, product `2029`,
version 1. This alone cannot associate a nearby case with a bonded pair.

| Route | Service / characteristic | Start / Stop |
| --- | --- | --- |
| DULT | `15190001-12F4-C226-88ED-2AC5579F2A85` / `8E0C0001-1D68-FB92-BF61-48377421680E` | `00 03` / `01 03` |
| Hawkeye configuration | `FD44` / `4F860002-943B-49EF-BED4-2F730304427A` | `01 00 02` / `01 01 02` |
| Hawkeye non-owner | `FD44` / `4F860003-943B-49EF-BED4-2F730304427A` | `01 00 03` / `01 01 03` |

DULT Command Response is exactly six bytes, `02 03` + u16 LE request opcode
+ u16 LE status. Completion is `03 03`. See
[DULT draft 03, section 3.13.4](https://datatracker.ietf.org/doc/html/draft-ledvina-apple-google-unwanted-trackers-03#section-3.13.4).
Hawkeye configuration uses seven bytes, `01 0B 02` plus the two words.
Completion is `01 0D 02`. The non-owner reply format is unknown.

The test helper bounds the entire Start window to two seconds, attempts
Stop once on exit and restores and reads back the original CCCD. A timed-out
or cancelled operation invalidates confirmation on that connection.
A late Start callback cannot confirm Stop. The helper leaves bonds intact.
