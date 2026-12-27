# Compare a Pixel run with two iPhone references

## Listening on a supported Pixel

Standard builds include the [guided comparison](../../../README.md#hearing-test)
for AirPods Pro 3 running 9B47. The volume reader requires a rooted Pixel
10 Pro XL on Android 17, a verified Bluetooth build and the
[Xposed module and AAC-ELD startup opt-in](../../../AAC-ELD-XPOSED.md#what-you-need).
The phone sends stereo audio to one ear at a time with the AirPods in
hearing-test mode. Responses stay out of the audiogram importer and the
hearing aid settings. Results are source levels in dBFS. The physical output
and equivalent dB HL have not been calibrated.

1. In a quiet room, pause other playback, calls, microphone use, head tracking
   and heart rate. Check that Android mono audio is off and balance is centered.
   Keep both buds in, use the same listening mode and settings throughout,
   and start between 9 and 16 of 25.
2. Open **Hearing Health → Hearing Test**. Optionally choose **Set up Do Not Disturb**
   to allow LibrePods to silence interruptions during testing. Complete the
   local readiness questions and run the silent 20-second room check. The next step uses
   the existing fit clip and requires a good seal in both ears.
3. Start each ear separately. The check requires a fresh volume reading and
   lowers media to 9/25 if necessary. If the last receiver report is over
   five minutes old at 9/25, the Bluetooth reader can request the
   same 46/127 level once while idle. An exact new acknowledgement on the
   same link is required. It checks 46/127 before and after each
   interval. Stop if uncomfortable. After muting playback and verifying mode
   exit, LibrePods attempts to restore only its own change. Check the slider
   if restoration is uncertain.
4. Tap once per audible group of three, even for one beep. The ring briefly
   shows **Tap received** on contact. It confirms the touch regardless of
   timing or correctness. Leave silent intervals unanswered. Each ear has
   two silent controls. A response during either one stops that ear. Keep
   responding the same way through the independent checks at the end.
5. Copy the four-column results CSV while the results screen is open.
   Store it privately along with the setup and fit notes. Only the
   [private bench build](../README.md#private-pixel-path) also keeps a
   separate local [trial history](#trial-history).

### Mode and noise checks

The guided test uses a dedicated Android mode, **LibrePods hearing checks**.
With notification policy access, it starts before measuring the room, stays on
between successful steps and ends after the right ear, on interruption or when
you leave.
It allows media and alarms, leaves other modes alone and requests a timeout
after nine minutes from the last step in case LibrePods exits unexpectedly.
Android may delay that timeout. If the notification service fails temporarily
at timeout, LibrePods requests one more cleanup a minute later for the same
session. All three checks also request exclusive audio
focus. Without policy access, only the audio focus request applies and alerts
can still interrupt the test.

After an interruption, wait for the player to stop, then retry the unfinished
ear on the same screen. If the app could not confirm volume restoration,
check the media slider before choosing to retry. The completed left ear stays
in memory while the same connection, primary earbud and fit are current.
Reconnecting or removing an earbud requires fresh checks. Restart Bluetooth
after updating the module so it loads the matching volume reader.

The player primes the stereo route with silence. Each ear requires an Off
read, verified entry, a live mode heartbeat and a fresh eight-band SPL0
room estimate before any tone. The player uses the reports supplied by
test mode. It does not start the separate diagnostic timer. A High room
reading silences the rest of that group and discards its tap. The same
group repeats once the room settles. Before scoring, the app also checks
the recorded room classifications from queueing through the response
cutoff. This catches late and batched readings that the player missed.
A failed heartbeat or changed route interrupts the ear.

On Pixels with the native stream observer, the player checks fresh
AAC-ELD state before and after each group. A changed media stream,
encoder reset, microphone takeover or new expired source frames end
the attempt. A phone without that observer still checks volume,
routing and Android underruns. Its results flag the missing check.
These checks cannot establish the pressure at the ear.

Before each tone group, LibrePods sends its frequency, nominal relative
level and ear to the AirPods through the discovered `A4120003` tone
characteristic. The write command confirms local submission only. It
provides no acknowledgement from the earbuds or measurement of the
sound delivered to an ear.

The app also checks SPL0 auditory and instantaneous readings around the
pulses for possible interference. A missed group flagged for interference
at a relative level of zero or higher gets one retry at the same frequency
and peak. The next room-valid answer counts with its own interference flag.
Pauses for a loud room do not consume the retry.
Missing or mistimed readings leave the interference estimate unknown.

### Source levels and trial selection

The relative scale places zero at −66 dBFS at 1 kHz. At other frequencies
the app adds the standard B788 trim, interpolating between knots in Hz.
For example, zero at 2 kHz is −63.25 dBFS. These anchors are fixed across
runs. Neither the iPhone references nor the saved hearing profile set them.

Each ear starts at 1 kHz and −60 dBFS. The opening sequence follows the
fresh iPhone test order recovered from 24A446. It samples 1, 2, 4 and 8 kHz,
then 500 and 250 Hz. It steps down 10 dB after a response and up 10 dB
after a miss. At 1 kHz, 8 kHz and 250 Hz it continues until a reversal or
the digital limit. The other three get one probe each. The 500 Hz probe
follows the last 1 kHz response. Other probes follow the preceding one.
All peaks include the frequency trim and stay within −84 to −43 dBFS.

All opening responses feed a Gaussian process model for that ear. It fits
the probability of hearing a group across frequencies and levels. The
adaptive step uses 35 positions equally spaced in `6 × asinh(Hz / 600)`
plus six fixed frequencies. It ranks playable levels on a 2.5 dB grid
by expected information gain, adjusts for an imbalance of heard and
missed groups, and limits the resulting peak to the same digital range.
This can produce fractional frequencies and levels between grid points.

Each of the 41 positions needs two responses on each side within 12.5 dB
of its fitted 50% crossing. The frequency windows overlap. As in 24A446,
when a listener hears a group exactly at the model minimum of −10, the
fit adds an inferred miss at −11 before that observation. This keeps the
search from repeating the same quietest group. No additional tone plays.
Only actual presentations and taps appear in trial history.

After three scored misses at the −43 dBFS ceiling at one frequency,
LibrePods stops asking at that frequency and continues with any other
unfinished positions. Those misses still count toward the limit if the
model prunes them. If coverage remains incomplete when no positions are
left to sample, the ear ends without an estimate. This limit is specific
to the LibrePods digital range.

The model can discard contradictory responses and refit. The opening and
adaptive phases stop at full coverage, 85 active model rows or 85 actual
observations, whichever comes first. Incomplete model coverage withholds
the ear. At a reported pitch where coverage depends on inferred misses,
LibrePods withholds that estimate and marks it `limited`. A number still
requires two actual heard and two actual missed groups in the window.

The final fit uses a denser grid of 85 frequencies and 100 levels. The
eight reported peaks are estimates of where the model gives a 50% chance
of hearing a group. A reported peak can fall between played levels, and
nearby pitches can inform it even when few groups played at that exact
frequency.

The app then checks 1, 2, 3, 4 and 6 kHz in shuffled rounds. Each search
starts independently of the model and uses only its own responses. It
takes 6 dB steps to bracket a change, then tests adjacent 3 dB levels.
Each side needs two matching responses. A split vote gets a third
presentation. The check reports the heard side of the bracket. If either
1 kHz result is missing or the two differ by more than 6 dB, retry that
ear. The other four checks help assess agreement. The summary CSV keeps
the model estimates separate from these checks. Each repeat grid ends
at the last playable 3 dB step. For example, the highest repeat peaks
are −45.25 dBFS at 2 kHz and −43.75 dBFS at 4 kHz. A repeat can be
outside that range even if the fitted estimate is within the source limits.

The comparison aims for 3–4 seconds between group starts, including the
existing response interval and queued silence. This cadence is an estimate.
Room pauses and Bluetooth checks can extend it. Each group uses the same
three pulses spaced 400 ms apart. The oscillator advances through the
silent lead-in and both gaps, including for intermediate frequencies.
The response window lasts 2.1 seconds from the expected first pulse at
the playback head. Scoring and the trace use the same onset. A touch
must begin before the cutoff, even when Android takes up to 100 ms longer
to deliver it. Bluetooth output latency remains unmeasured.

| Hz | Standard trim (dB) | Alternate trim (dB) |
|---:|---:|---:|
| 250 | +10.75 | +12.70 |
| 500 | +2.75 | +3.79 |
| 1000 | 0.00 | 0.00 |
| 2000 | +2.75 | +3.45 |
| 3000 | +2.00 | +6.56 |
| 4000 | +1.25 | +5.25 |
| 6000 | −2.50 | +3.25 |
| 8000 | −0.50 | +2.00 |

Each column is relative to that curve's own 1 kHz value. At a fixed input
label the alternate 1 kHz offset is 3.867293 dB lower. Analysis uses the
original offsets to preserve that difference. The phone always uses the
standard grid. Both hypotheses can be evaluated on the same recorded peaks.
Ordinary media processing, including EQ and Media Assist, may change the
heard levels. Leave settings unchanged and note their state between runs.

### Trial history

With `-PpixelHearingBench=true`, LibrePods keeps up to 12 recent ear attempts
in the app's private `noBackupFilesDir/listening-history` directory. Left and right each count
as one attempt. A trial transcript can contain responses and interference
evidence. Use **Clear listening history** on the listening instructions
or results page to remove the files. This leaves the current results
and hearing profile intact. Standard builds offer **Clear previous listening
history** if files from a bench build remain. Use the two-ear summary CSV
for `compare.py`.

Each CSV row is a presentation, including interrupted groups and retries.
`begin_ms`, `sent_ms`, `queued_ms`, `first_pulse_ms`, `end_ms` and touch times
are milliseconds since the ear attempt began. `sent_ms` records local
submission. Silent controls leave the tone and submission fields empty.
`first_pulse_ms` estimates the start at the playback head. The scorer allows
100 ms for touch delivery after the deadline without extending the response
window. Each tap carries down time, dispatch time and classification.
Frame entries give milliseconds relative to the first pulse and the raw
auditory, instantaneous and stationary values. Fields inside entries use
`|` and lists use `;`. An empty `masked` field means no decision.
The final row keeps model estimates for a completed ear and any separate
confirmation results. Neither raw audio nor device identifiers are stored.

## Offline comparison

Run offline with Python 3.8+ from this directory. Keep both inputs, the
printed report and any output CSV private and outside the repository.

```sh
python compare.py /private/references.json /private/pixel.csv --output /private/residuals.csv
python compare.py /private/references.json /private/pixel.csv --alternate R
python compare.py /private/references.json /private/pixel.csv --trials /private/left.csv /private/right.csv
python -B -m unittest -v
```

The CSV header must be `ear,hz,peak_dbfs,status`. Supply one row per ear
(`L`, `R`) and frequency (250, 500, 1000, 2000, 3000, 4000, 6000, 8000 Hz),
in any order. An `ok` or `ok_noise` peak must be finite and between -84
and -43 dBFS inclusive. The latter marks all estimates for an ear whose
joint fit retained a noise-flagged observation. The comparison includes
those peaks and prints a warning. A flagged repeat alone does not affect
the exported fit. Leave the peak empty for `below`, `above`, `limited`
and `inconsistent`.
These rows retain their status and never count as estimates. The app marks
a fitted relative level at or below −10 as `below` even if that digital
peak would be playable. This is the lower edge of the adaptive grid.

With `--trials`, supply a complete left and right trial history from the
same run. The tool checks all 16 fitted values and statuses against the
summary. It reports the independent repeats and their differences from
the unrounded estimates without changing the reference fit. A repeat
more than 6 dB away gets the same flag as on the phone. The repeat noise
flag covers accepted confirmation trials only.

`exact_presentations` counts opening and adaptive groups scored at that
exact frequency before model pruning. Nearby pitches, retries, silent
controls and confirmation groups are excluded. A small count means the
fit may depend heavily on responses at neighboring frequencies.

The JSON object needs `frequencies_hz` with the same eight bands and
`observations` with two distinct `date` values (YYYY-MM-DD). Each observation
has `left` and `right` objects. Each contains eight numeric `thresholds_db_hl`
in the supplied frequency order and a `noise_flag_hz` list (possibly empty).
An asterisk in the report or `noise_flag=1` in the output CSV comes from
the iPhone reference for that date. Pixel trial interference is recorded
separately. Flagged reference points remain in the fit with no assumed
correction.

## Reading the result

For each usable peak, the raw difference is the Pixel peak minus the B788
offset minus the iPhone reference at that ear and frequency. The offsets
are the eight exact test frequencies from iOS 24A446 HearingTest, B788
normal and rear-vent-occluded tables. Both ears default to the normal
hypothesis. Use `--alternate L`, `R` or `LR` to check the other hypothesis
on the named ears. The tool cannot infer vent state.

The common offset is the median raw difference across both ears on the
newer date. Subtracting that same number on both dates preserves differences
between ears and dates. Positive residuals mean the Pixel point sits higher
than the aligned reference. At least five usable peaks per ear are required.
Otherwise only raw differences are shown.

On the newer date, `held_out_db` repeats the fit without **either ear**
at the frequency being checked. It stays empty if fewer than five peaks
per ear remain. Summaries give median absolute errors and usable counts
per ear and pooled. The optional CSV has 32 rows, including missing estimates.

One shared offset cannot correct frequency-dependent playback changes,
fit, ambient noise or differences between sessions. The comparison gives
relative differences only. It cannot establish Pixel hearing levels or
prescribe gain.
