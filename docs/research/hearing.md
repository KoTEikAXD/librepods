# Hearing measurements and host comparisons

[Android controls](../../android/README.md#hearing-settings) · [Hearing protocol](../protocol/hearing.md) · [Receiver reports](../protocol/telemetry.md#in-case-self-check)

These observations cover individual devices, firmware replays and offline
fixtures. Per-ear output calibration on Android remains unverified.

## Speaker and vent checks on Pro 3

The iOS 27.0.1 (24A446) hearing diagnostic reads the two result words on
`2027`. Speaker is bit 9, rear vent bit 10 and front vent bit 11. The
history tracks consecutive faults by component and physical ear. Reading
the same dates again does not advance it. The separate
`_isANCScoreSupported` branch only passes bytes 25–32 to the ANC loss
decoder for product `201B` with record version greater than 3.

The [in-case check](../protocol/telemetry.md#in-case-self-check) on 9B47 uses shaped
pseudorandom noise and three microphone paths. The `caOn` preset routes
the responses to DSP stage 56 in selector order 2, 1, 0. Each contributes
six averages of magnitude in dB. The 384-point transform at 24 kHz gives
62.5 Hz spacing. The endpoints below are bin centers.

| Inclusive bins | Hz |
| --- | --- |
| 4–5 | 250–312.5 |
| 6–12 | 375–750 |
| 13–23 | 812.5–1437.5 |
| 24–45 | 1500–2812.5 |
| 46–99 | 2875–6187.5 |
| 100–128 | 6250–8000 |

For each of the 18 inputs the stage subtracts the matching center in
vector 7 and divides by the scale in vector 6. The fourth of six models
checks the speaker. Its layer sizes are 18 → 10 → 5 → 2. The call sequence
fits two ReLU layers followed by a two-way softmax. The replay models
the vector math and final index selection because the DSP ROM is absent
from the update.

* **Number.** The DSP multiplies the second float of vector `0x83` by 100
  and truncates it. Body offset 10 of the 806-byte diagnostic becomes
  byte 25 (left) or 26 (right) of the saved reply. An output of 0.875
  yields 87. The number gives no calibrated probability, percentage of
  mesh covered or acoustic loss. Front and rear vent codes occupy 29/30
  and 31/32 respectively.
* **Decision.** Scalar `0x74` supplies the class index to body offset 18.
  Class 1 sets speaker bit 9. The likely rule selects the larger output
  before truncation. Exact ties remain unresolved. The separate `0x84`
  getter applies a strict threshold but the saved report uses `0x83`.
  Never reconstruct the bit by comparing the byte with 50.
* **Freshness.** Numeric bytes can change while the result and timestamp
  stay unchanged. Even the longer diagnostic truncates each response bin.
  In a synthetic replay two identical stored spectra yielded speaker codes
  24 and 65 from different full-precision inputs. Use valid, dated result
  words for component history. A speaker fault alone cannot identify debris
  or a particular mesh.

The [in-ear fit test](../protocol/hearing.md#what-the-fit-reply-measures-on-9b47) measures a
different filter. There is no established conversion between a change
in that filter and the in-case speaker score.

## Internal tone measurements on Pro 3

The best candidate for the 9B47 tone analyzer is the inward microphone.
The audio processor feeds stage 54 from graph input 1. In a firmware replay,
only the third channel of the eight-channel `src1` receive buffer reached
this input. The route from the physical microphone into that buffer still
needs confirmation.

The controller passes the header address, data address and size of the
`src1` ring to `d2Sc` (`ANCIn0`) before activating it. The stored format
is 24 kHz with eight 32-bit samples per frame. The 12,288-byte ring holds
three blocks of 128 frames each. The reader separates the channels, then
the graph wrapper takes them in order `0 2 3 1 4 6 5 7` (zero-based).
The analyzer copies six blocks, spanning two turns of the ring.

Stage 54 vector 1 holds one power and four distortion ratios. The diagnostic
combines them into one code at internal offset 4. All 256 possible codes
on each side produced identical `A4120002` replies in a firmware replay.
The advertised HostLibHID acoustic feature is disabled on the production
initialization path. The smaller meter reports have separate handlers.
The [fit reply](../protocol/hearing.md#what-the-fit-reply-measures-on-9b47) carries a different
filter response. None of these Pixel readings supplies calibrated in-ear SPL.

The [in-case self-check](../protocol/telemetry.md#in-case-self-check) uses an internal
generator. The 9B47 Pro 3 controller supplies these settings to the DSP.
They describe the self-check only. They are unsuitable as hearing-test
playback levels, pressure references or audiogram corrections.

| Tone (Hz) | 250 | 500 | 1000 | 2000 | 3000 | 4000 | 6000 | 8000 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Generator setting (dB) | −8.5 | −16.5 | −19.2 | −16.5 | −17.2 | −18.0 | −21.7 | −19.7 |

On the ordinary analysis path, the DSP schedules the frequency change
five blocks after the request and starts reading the result at block 12.
At 24 kHz with 128 frames per block this leaves about 37 ms for a 32 ms
window. Skipping block five in a replay reached the read path without
updating the frequency. An old reading can therefore look plausible.
There is no evidence that a physical device missed that callback.

The three microphone trims control gain. In 9B47 the DSP passes base 10
and the trim divided by 20 to a ROM routine, modeled as a power function
in the replay. At or below −90 dB the gain is zero. A separate path reads
three values labeled Bot, Top and Err. The DSP copies the Err value
unchanged into stage 37 on phase 2 of 12. The controller reads the trims
from SysCfg. It tries `sycf.01` only if opening `sycf.00` fails. These
trims supply no verified conversion from digital units to pascals.

The 9B47 LEAP program in `Ldo1` splits two filtered values between an
Err monitor and an audio path. The monitor writes `0x49132A08` at
instruction row 1451. The audio path reads the Mic3 trim at row 1433
and feeds the third of eight consecutive writes to port `0x59` at row
1555. The channel index agrees with the analyzer input. The remaining
gap is the hardware connection between this port and the `src1` receiver.
The monitor branches before the trim and has separate coefficients and
unknown units. Its reading cannot substitute for tone power.

For a fresh, steady tone centered on an analyzer bin, the change in
fundamental power between two measurements is `10 log10(P2/P1)` dB.
Keep the earbud, frequency, gain, mode and processing path fixed. At all
eight test frequencies, a tenfold increase in synthetic sample amplitude
gave a 20 dB increase. The ready bit alone can be set during bypass, with
an old power value still present.

HostLibHID input 5 is also a poor candidate for a level reading. The 9B47
controller prepares a four-byte value after the report ID even though the
descriptor allocates two. One consumer maps the integers 1 and 2 to separate
states and gives everything else the same default. Another clears a counter
on 1 or 2. The stop path sets the value to 4. The actual length delivered
over WX and the meaning of those states remain unverified.

Absolute sound pressure requires a reference on that same channel. With
[Apple's real FFT scaling](https://developer.apple.com/library/archive/documentation/Performance/Conceptual/vDSP_Programming_Guide/UsingFourierTransforms/UsingFourierTransforms.html),
the half-scale step in the analyzer gives digital RMS `sqrt(P/384)` for a
coherent sine. The DSP's forward and inverse wrappers support that model,
but their ROM implementation is missing. To convert RMS into pascals we
still need the calibrated digital units per pascal at this tap for the
frequency in question. The 136.5 dB scale in the room meter belongs to a
different signal path.

An alternative is one known reference for the same path and frequency.
For positive powers, use `L = Lref + 10 log10(P / Pref)` with a known
reference level in dB SPL. This cancels a fixed transform gain. It still
requires a fresh reference measurement under the same processing conditions.
An audiogram threshold in dB HL cannot supply that reference.

The 595-byte DSP report (`0x00010000`) contains historical distributions.
The eight u16 bins at each of `0x196`, `0x1A6` and `0x1B6` count levels
split at 30, 40, 50, 60, 70, 80 and 90. The seven bins at `0x1D4` count
differences between the stationary drum and stationary levels, split at
−30, −24, −18, −12, −6 and 0. Equality goes into the higher bin. Six
archived rows had counts with zero downlink time. The field named
`pse_errmicavg_spl` was zero in all 25 archived 9B47 rows. One alternate
producer writes a constant 1 there as a format marker. Neither reading
can calibrate the level of a particular tone.

When that marker is set, the producer packs 96 signed pairs from the
adaptive filter into fields that usually carry other metrics. It retains
odd spectral indices 1 through 191. On the 24 kHz, 384-point grid the
closest samples to 8 kHz are 7,937.5 and 8,062.5 Hz. The capture branch
accepts modes 1 and 6 and excludes hearing-test mode 9. A retained
snapshot could therefore predate the test even if received during it.

## Pixel and iPhone comparisons

The [private Pixel comparison](../../android/tools/hearing-audio-check/relative/README.md)
uses a separate mode session for each ear. A completed silent check and
two good seals precede the first ear. A silent stereo lead-in establishes
the route and Bluetooth volume. During a run the same mode characteristic
and SPL0 provider must stay live. The player pauses on High and repeats
any affected group. It silences the track before requesting mode exit.
These checks do not establish acoustic calibration.

Two silent Pixel checks received 205 and 207 valid reports with zero
rejects. Each confirmed mode 0 and unchanged fitting afterward. The
[private 8 kHz comparison](../../android/tools/hearing-audio-check/README.md#8-khz-comparisons-on-the-private-pixel-build)
found equal playback-indicator sequences (byte 6, 0 → 12 → 0) in ordinary
and hearing-test modes. The listener reported the second tone louder.
The order was fixed. This indicator cannot verify acoustic parity.
In an offline regular AAC-ELD replay at fixed gain, changing only the
onset within a 480-frame packet produced either 11 or 12 at byte 6.
The [per-channel digital check](../../android/tools/hearing-audio-check/README.md#check-both-channels)
can separate differences at the Android encoder input from local codec
error. It does not measure final acoustic output.

The iPhone's 13/16 request is upstream of the Bluetooth volume setter.
In the 24A446 A2DP profile with software volume enabled, a −10 dB device
write predicts 103/127. With remote volume changes supported and enabled
it can also suppress the write when the cached value is 101–106/127.
The active route, property and conversion during a hearing test remain
unconfirmed. Record the starting remote value and any acknowledged
changes. Never infer the actual gain from a slider or a missing command.

The test-only `IPhoneStimulusReferenceTest` compares the recovered iOS
oscillator and pulse envelope with independent numeric fixtures before
route gain and equalization. It emits no audio. The normal and occluded
rear-vent calibration curves for Pro 3 differ at every fitting frequency,
by up to 3.867 dB at 1 kHz. A stored vent flag or an SPL0 reading cannot
establish the current per-ear fit or validate the Android output path.

### Offline test result references

The [test fixtures](../../android/core/src/test/kotlin/me/kavishdevar/librepods/core/hearing/)
model three boundaries in iOS 27.0.1 (24A446). They accept synthetic data
and never create a live fitting.

* **Channel selection.** The one-input, two-output mixer writes unity for
  the selected ear and zero for the other. The empty selection fills both
  outputs. The fixture requires an explicit ear. This is the matrix supplied
  to the audio unit, before any downstream changes.
* **Interference.** For each model row, intersect the frequency neighborhood
  with the levels within 12.5 of the clamped crossing, including both edges.
  The half-width is `2.530248 − 0.07256762 × u`, where
  `u = 6 × asinh(Hz / 600)`. Interference selects the row and sets a flag
  that carries into empty rows. Four or more clean observations with both
  heard and missed responses clear it. Reset the flag for each ear.
* **Result bounds.** Project membership of the selected coordinates onto
  the eight result frequencies. Only an interpolated value of exactly 1
  sets the flag. A flagged value or the session minimum carries a lower
  bound. The session maximum carries an upper bound. An unknown selection
  stays unresolved. A lower bound above 20 dB HL in either ear takes the
  ambiguity path in this build. A measured value above 20 alone does not.

These are software routing decisions. The default modeled test range of
−10 to 85 dB HL is separate from the [fitted-record limits](../protocol/hearing.md#att-records). Mapping
live interference to individual trials, confirming the estimator's row
alignment and measuring per-ear acoustic output remain open.

## What the checks established

| Host and setup | Observation | Boundary |
| --- | --- | --- |
| Pixel 7 Pro, SDK 37 | AACP and ATT opened in Basic mode. Initial stock AHPS returned `0x0E`. Apple DID, restored stock and a later Apple DID session read both 104-byte records. | A subsequent stock session failed. History and readiness varied. The captures do not establish a vendor-only rule. |
| Note8, Android 13, Pro 3 / 9A348 | Six flag edits exercised all four Phone/Media combinations. Commands had `02` at byte 9 and reports `00`. Fourteen separate fitting writes returned the same 100-byte body with the normalized size. | The listener heard Hearing Aid changes. A separate preset comparison on AAC-LC produced no reported change despite matching CT writes. |
| Windows, Pro 3 / 9A348 | With Transparency enabled, changing only the 64 CT EQ bytes produced an audible difference. A later listener also distinguished Audiogram and Brightness / Strong in continuous AAC-ELD. | The earlier PME On/Off comparison was inconclusive. The processing location remains unresolved. |
| Pixel 7 Pro, AAC-ELD | [Two comparisons](../../android/PROTOCOL.md#pixel-7-pro-aac-eld-accommodations-check-2026-10-25) yielded no reported difference. | Matching the codec cannot establish Apple host processing. |
| Pixel 10 Pro XL | The accessory zeroed unused PME curves during a Hearing Aid transition with both destinations off. A later test confirmed On and Off, six identical fitting reads and no ATT writes. | Only that inactive transition justifies the narrow confirmation exception. |

Apple's `aufx/hear` host audio unit and accessory PME are distinct paths.
The apparent effect of one setting on one host cannot identify where
another host processes music. See the [Note8 and Windows captures](https://github.com/Ripthulhu/ntpods/blob/main/docs/research/NOTE8-ATT-WRITES-2026-10-24.md)
and [preset comparison](https://github.com/Ripthulhu/ntpods/blob/main/docs/research/MACOS-ACCOMMODATIONS-CAPTURE-2026-10-24.md).
