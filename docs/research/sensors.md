# Service discovery and context timing

[Sensor protocol](../protocol/sensors.md) · [Motion reports](../../android/SENSOR-PROTOCOL.md) · [9B47 capture archive](../airpods-pro3-9b47/capture-findings.md)

## Pixel service discovery

On one Pixel 10 Pro XL reconnect with Pro 3 / 9B47, the existing controls
showed five services before the full Classic disconnect. On reconnect
the first idle read took 269 ms. A fresh read passed. LibrePods recorded
one inline write 210 ms after opening the control session, requested WX at
827 ms and received nine descriptor batches at 2,740–2,797 ms. The same
session reached 20 distinct services without a primary change. The viewer
verified `drvcomm` and `neorelay` at location 2. That build announced Mac
before notifications. No matched run isolated the effect of `45` or
`24`. The hearing meter and raw input were not tested on that connection.

The following hardware observations used the earlier two-socket sequence.
They establish a baseline for comparing the single-socket path.

| Pixel / 9B47 observation | Result |
| --- | --- |
| Full Classic reconnect without priming, then an idle primary change | Five services persisted on two links. |
| Primed retry during music on an existing link | Five remained after 45 s. A later primary change with music paused exposed 20 without another host request. Both swap directions worked in separate runs. |
| Fresh idle Classic link, one-shot setup | Fast Connect at 259 ms. First 20 descriptors 635–713 ms after replacement acceptance, before the WX request at 864 ms. A second 20 arrived at 928–1,016 ms. |
| Fresh idle link, automatic option only | Fast Connect at 258 ms. First 20 descriptors at 361–473 ms, then the same 20 after the 874 ms query. Primary stayed right. No raw forwarding. |

Count unique services across bursts. If five remain after a primed retry
and a current `08` role is available, the guide can suggest pausing,
docking only the indicated primary for ten seconds and wearing it again.
The first fresh-link test bound driver 1 and relay 9 at location 1. Never
hardcode these IDs.

The [firmware evidence](../airpods-pro3-9b47/host-features.md#opcode-0x45-minimal-frame-and-measured-boundaries)
suggests a later provider snapshot can sample a changed peer budget.
A descriptor query enumerates eligible services. The recordings do not
reveal the live budget, category mask or exact snapshot time.
LibrePods leaves the persistent `stdymode` feature untouched. Its read
handler returns an error, input 9 can predate a queued change and a change
can propagate to the other bud.

### How Apple signals Fast Connect

The iOS 27.0.1 (24A446) `bluetoothd` has two paths. The same
`Device/EnableHDR` and controller check selects a larger local receive MTU
and controls the optional indication on each path. This is static evidence
for one iOS build. The available live Apple captures are from a Mac.

| Setup path | Order when the check passes |
| --- | --- |
| Ordinary AACP | After service 4 connects, send source features (`4D`), then `04 00 04 00 45 00`, then the notification filter (`0F`) on the same socket. |
| Profile Fast Connect (PFC) v5 at both ends | In the type 3 AACP descriptor, send channel parameters (`01`), an empty tag (`19 00`), then source features (`1A 08` and eight bytes). On success, process queued events without repeating the standalone setup. |

With an older PFC version on either end, the completion handler selects
standalone setup again. The empty tag belongs inside the PFC descriptor.
It is **not** a standalone AACP command. Neither iOS path requires the
temporary control socket used in LibrePods’ discovery experiment.

On Pro 3 / 9B47, both indications can update the [same per-peer value](../airpods-pro3-9b47/host-features.md#opcode-0x45-minimal-frame-and-measured-boundaries).
The host's receive MTU matters because it limits what the buds can send
back. Four archived Pixel service-4 connections advertised 8,087 bytes
from the phone and 2,582 from the buds. This establishes capacity on those
connections. It does not confirm that the update ran or the timer started.

The [source-type announcement](../airpods-pro3-9b47/host-features.md#how-the-iphone-announces-its-source-type)
is a separate step. Both iOS setup paths reach it after requesting
capabilities. Keep the source type fixed when comparing Fast Connect
behavior across runs.

### Mac profile setup and the hearing meter

The name **Fast Connect** covers two different messages here. On the Intel
Mac running Tahoe 25G342 with Pro 3 firmware 9B47, the AirPods initiated
Profile Fast Connect (PFC) in an L2CAP Echo request. The Mac negotiated
the profile channels together. PFC type 6 came **from the AirPods**.
LibrePods’ optional six-byte `04 00 04 00 45 00` travels **to the AirPods**
on an already accepted AACP control channel.

| Same Mac capture, 5 December 2026 | Ordinary control setup | Profile Fast Connect |
| --- | --- | --- |
| Control initialization | Service 4 handshake, then `4D` | Capabilities in the profile descriptor, then configuration and completion |
| WX discovery | Two empty field-4 requests | Same two requests |
| Published services | 16, 14, 18, 19, 20 | Same five, including HostLibHID at 19 |
| After the primary changed | Five again, without a new query | Five again, without a new query |

Neither path showed a standalone `45` or a HostLibHID timer request.
The Mac capture demonstrates one-pass profile setup. It does not show
how to get 20 providers or start the hearing meter. The `45 00` in the
Mac’s profile configuration is a **69-byte length**.

On 9B47 the meter checks a live per-peer value at `0xc0e68`. An offline
replay of feature 1 with a 200 ms interval returned SET `0xe00002c2` and
HID `02 05` at 1009, matching a Pixel rejection. At 1010 the same
request reached the scheduler. The [publication path](../airpods-pro3-9b47/host-features.md#opcode-0x45-minimal-frame-and-measured-boundaries)
uses a snapshot of this value. A catalog count cannot establish timer
access. Verify the SET reply and fresh readings separately.

## Context timing

Across 57 Tahoe captures, 139 conversation reports and 30 matching context
messages appeared. Nine flag-0 messages followed stage 8 by 1–30 ms.
Ten flag-1 messages followed stage 9 by 91,447–92,040 ms. In a separate
Pixel check, Transparency followed five stage-1 starts within 2–7 ms.
Ducking was audible. No recognized flag, stage 8 or stage 9 appeared
in about 225 s. This leaves the delayed stage-9 association untested there.
