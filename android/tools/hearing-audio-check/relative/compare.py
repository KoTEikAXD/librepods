#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Compare digital Pixel peaks with two iPhone references offline, in relative dB."""
import argparse
import csv
import json
import math
import re
from datetime import date
from pathlib import Path
from statistics import median


HZ = (250, 500, 1000, 2000, 3000, 4000, 6000, 8000)
KEYS = [(ear, hz) for ear in ("L", "R") for hz in HZ]
HEADER = ["ear", "hz", "peak_dbfs", "status"]
CHECKED = (1000, 2000, 3000, 4000, 6000)
# iOS 24A446 HearingTest, B788. Exact frequency knots, in HZ order.
NORMAL = dict(zip(HZ, (-83.5, -91.5, -94.25, -91.5, -92.25, -93, -96.75, -94.75)))
ALTERNATE = dict(zip(HZ, (-85.421743, -94.325689, -98.117293, -94.668527,
                          -91.560364, -92.864148, -94.870524, -96.115663)))


def require(condition, message):
    if not condition:
        raise ValueError(message)


def unique_fields(pairs):
    obj = dict(pairs)
    require(len(obj) == len(pairs), "duplicate JSON field")
    return obj


def bands(values):
    return (isinstance(values, list) and all(type(h) is int and h in HZ for h in values)
            and len(set(values)) == len(values))


def references(path):
    doc = json.loads(path.read_text(encoding="utf-8-sig"), object_pairs_hook=unique_fields)
    require(isinstance(doc, dict), "expected a JSON object")
    grid, observations = doc.get("frequencies_hz"), doc.get("observations")
    require(bands(grid) and len(grid) == len(HZ), "expected eight distinct reference bands")
    require(isinstance(observations, list) and len(observations) == 2, "expected two references")
    result = {}
    for obs in observations:
        require(isinstance(obs, dict) and isinstance(obs.get("date"), str), "missing date")
        day = obs["date"]
        require(date.fromisoformat(day).isoformat() == day and day not in result,
                "expected distinct YYYY-MM-DD dates")
        result[day] = {}
        for side in ("left", "right"):
            record = obs.get(side)
            require(isinstance(record, dict), f"{day} missing {side} ear")
            levels, flags = record.get("thresholds_db_hl"), record.get("noise_flag_hz")
            require(isinstance(levels, list) and len(levels) == len(grid) and
                    all(type(x) in (float, int) and math.isfinite(x) for x in levels),
                    f"{day} {side} needs eight finite thresholds")
            require(bands(flags), f"{day} {side} needs a list of distinct flagged bands")
            for hz, level in zip(grid, levels):
                result[day][side[0].upper(), hz] = (level, hz in flags)
    return dict(sorted(result.items()))


def reading(text, status, where):
    if status in ("ok", "ok_noise"):
        require(re.fullmatch(r"-[0-9]+(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?", text),
                f"{where} expected numeric peak_dbfs")
        peak = float(text)
        require(-84 <= peak <= -43, f"{where} peak outside -84 to -43 dBFS")
        return status, peak
    require(status in ("below", "above", "limited", "inconsistent") and text == "",
            f"{where} invalid status or nonempty peak")
    return status, None


def pixel_rows(path):
    result = {}
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.reader(stream, strict=True)
        require(next(reader, None) == HEADER, "expected " + ",".join(HEADER))
        for row in reader:
            where = f"CSV line {reader.line_num}"
            require(len(row) == len(HEADER), f"{where} needs four fields")
            ear, band, text, status = row
            require(ear in ("L", "R") and band in map(str, HZ), f"{where} invalid ear or Hz")
            key = ear, int(band)
            require(key not in result, f"{where} duplicate ear and Hz")
            result[key] = reading(text, status, where)
    require(len(result) == len(KEYS), "expected all 16 ear and frequency pairs")
    for ear in ("L", "R"):
        statuses = {result[ear, hz][0] for hz in HZ}
        require(not {"ok", "ok_noise"}.issubset(statuses), f"{ear} fit cannot mix ok and ok_noise")
    return result


def trace_levels(text, expected):
    result = {}
    for item in text.split(";"):
        hz, peak, status = item.split("|")
        require(hz in map(str, expected) and int(hz) not in result, "unexpected or repeated trace frequency")
        result[int(hz)] = reading(peak, status, "trial result")
    require(len(result) == len(expected), "missing trial results")
    return result


def trial_checks(path, ear, pixel):
    """Keep independent checks out of the model fit and both reference offsets."""
    counts = dict.fromkeys(HZ, 0)
    noisy = set()
    confirmed = set()
    model = checks = None
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream, strict=True)
        fields = reader.fieldnames or []
        needed = {"ear", "trial", "phase", "hz", "masked", "disposition", "session",
                  "model_hz_dbfs_status", "check_hz_dbfs_status"}
        require(needed.issubset(fields) and len(set(fields)) == len(fields), "invalid trial header")
        for i, row in enumerate(reader, 1):
            require(None not in row and None not in row.values() and row["ear"] == ear
                    and row["session"] == "complete" and row["trial"] == str(i) and model is None,
                    f"expected one completed {ear} attempt in order")
            if "no_restore_warning" in row:
                require(row["no_restore_warning"] == "true", f"{ear} trial restoration unconfirmed")
            if row["disposition"] == "accepted":
                hz = float(row["hz"])
                require(250 <= hz <= 8000 and row["masked"] in ("", "true", "false"), "invalid trial")
                if row["phase"] == "CONFIRMATION":
                    require(hz in CHECKED, "unexpected repeat frequency")
                    confirmed.add(hz)
                    if row["masked"] == "true":
                        noisy.add(hz)
                else:
                    require(row["phase"] in ("OPENING", "ADAPTIVE"), "unexpected trial phase")
                    if hz in counts:
                        counts[hz] += 1
            else:
                require(row["disposition"] in ("control", "room_retry", "masked_retry"),
                        "unexpected trial disposition")
            if row["model_hz_dbfs_status"] or row["check_hz_dbfs_status"]:
                model = trace_levels(row["model_hz_dbfs_status"], HZ)
                checks = trace_levels(row["check_hz_dbfs_status"], CHECKED)
    require(model is not None and confirmed == set(CHECKED), "incomplete trial history")
    result = {}
    for hz in HZ:
        status, peak = pixel[ear, hz]
        require(model[hz] == ("ok" if status == "ok_noise" else status, peak),
                f"{ear} trial results do not match the Pixel summary at {hz} Hz")
        check, repeat = checks.get(hz, ("", None))
        delta = repeat - peak if repeat is not None and peak is not None else None
        result[ear, hz] = dict(exact_presentations=counts[hz], repeat_status=check,
                               repeat_dbfs=repeat, repeat_noise=int(hz in noisy) if check else None,
                               repeat_minus_fit_db=delta)
    return result


def fit(raw, omit_hz=None):
    sample = {key: value for key, value in raw.items() if key[1] != omit_hz}
    if any(sum((ear, hz) in sample for hz in HZ) < 5 for ear in ("L", "R")):
        return None
    return median(sample.values())


def compare(refs, pixel, alternate=""):
    offsets = {ear: ALTERNATE if ear in alternate else NORMAL for ear in ("L", "R")}
    newer = max(refs)
    raw = {}
    for day, reference in refs.items():
        raw[day] = {(ear, hz): peak - offsets[ear][hz] - reference[ear, hz][0]
                    for (ear, hz), (_, peak) in pixel.items() if peak is not None}
    common = fit(raw[newer])
    held_out = {hz: fit(raw[newer], hz) for hz in HZ}
    rows = []
    for day, reference in refs.items():
        for ear, hz in KEYS:
            delta = raw[day].get((ear, hz))
            check = held_out[hz] if day == newer else None
            rows.append(dict(date=day, ear=ear, hz=hz, status=pixel[ear, hz][0],
                             vent="alternate" if ear in alternate else "normal",
                             noise_flag=int(reference[ear, hz][1]), raw_difference_db=delta,
                             residual_db=None if delta is None or common is None else delta - common,
                             held_out_db=None if delta is None or check is None else delta - check))
    return common, rows


def display(value):
    return "-" if value is None else f"{value:+.2f}"


def errors(group, metric):
    def summary(ear):
        values = [abs(r[metric]) for r in group if r[metric] is not None and r["ear"] in ear]
        return f"{ear} {median(values):.2f} (n={len(values)})" if values else f"{ear} unavailable"

    return "  ".join(summary(ear) for ear in ("L", "R", "LR"))


def report(common, rows):
    print("B788 vent hypothesis:", ", ".join(sorted({r["ear"] + " " + r["vent"] for r in rows})))
    newer = max(r["date"] for r in rows)
    if "repeat_status" in rows[0]:
        print("Independent checks. Exact counts include scored model presentations before pruning.")
        print("ear    Hz   exact   repeat dBFS    repeat minus fit dB   repeat status")
        for r in rows:
            if r["date"] != newer or not r["repeat_status"]:
                continue
            delta = r["repeat_minus_fit_db"]
            status = r["repeat_status"]
            if status == "ok" and delta is None:
                status = "no fitted peak"
            if delta is not None and abs(delta) > 6:
                status = "over 6 dB off"
            if r["repeat_noise"]:
                status += " (noise)"
            print(f" {r['ear']}  {r['hz']:4d}   {r['exact_presentations']:5d}   {display(r['repeat_dbfs']):>11s}"
                  f"   {display(delta):>19s}   {status}")
    if common is None:
        print("Unaligned. Need at least five ok peaks per ear. Only raw differences are available.")
    else:
        print(f"Common offset {display(common)} dB fitted on {newer} and fixed for both dates.")
    print("* Background noise may have obscured quieter tones. Flagged references are included.")
    if any(row["status"] == "ok_noise" for row in rows):
        print("ok_noise marks an ear whose Pixel fit used noise-flagged responses. These peaks are included.")
    print("Relative differences only. No acoustic calibration or gain recommendations.")
    for day in sorted({r["date"] for r in rows}):
        group = [r for r in rows if r["date"] == day]
        print(f"\n{day}   ear    Hz   status         raw dB    residual dB" +
              ("    held-out dB" if day == newer else ""))
        for r in group:
            flag = "*" if r["noise_flag"] else " "
            print(f"             {r['ear']}  {r['hz']:4d}{flag}  {r['status']:12s}"
                  f" {display(r['raw_difference_db']):>7s} {display(r['residual_db']):>14s}" +
                  (f" {display(r['held_out_db']):>14s}" if day == newer else ""))
        if common is not None:
            print("Median absolute residual (dB):", errors(group, "residual_db"))
            if day == newer:
                print("Held-out median absolute error (dB):", errors(group, "held_out_db"))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("references", type=Path, help="two dated references in JSON")
    parser.add_argument("pixel", type=Path, help="16-row Pixel CSV")
    parser.add_argument("--alternate", choices=("L", "R", "LR"), help="assume occluded rear vent on these ears")
    parser.add_argument("--trials", type=Path, nargs=2, metavar=("LEFT", "RIGHT"),
                        help="include independent checks from both completed ear transcripts")
    parser.add_argument("--output", type=Path, help="write the 32 comparisons to a private CSV")
    args = parser.parse_args(argv)
    try:
        pixel = pixel_rows(args.pixel)
        common, rows = compare(references(args.references), pixel, args.alternate or "")
        if args.trials:
            checks = trial_checks(args.trials[0], "L", pixel)
            checks.update(trial_checks(args.trials[1], "R", pixel))
            for row in rows:
                row.update(checks[row["ear"], row["hz"]])
        if args.output:
            if args.output.exists():
                require(not any(args.output.samefile(p) for p in [args.references, args.pixel] + (args.trials or [])),
                        "output must differ from every input")
            with args.output.open("w", encoding="utf-8", newline="") as stream:
                writer = csv.DictWriter(stream, fieldnames=rows[0].keys())
                writer.writeheader()
                for row in rows:
                    writer.writerow({k: round(v, 6) if isinstance(v, float) else v for k, v in row.items()})
        report(common, rows)
    except (ValueError, OverflowError, csv.Error, OSError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    main()
