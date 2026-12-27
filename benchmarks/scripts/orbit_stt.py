"""Interactive ORBIT speech benchmark. Python 3.10+, adb, no APK changes."""
import argparse
import json
import os
import re
import shutil
import statistics
import subprocess
import threading
import time
import unicodedata
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "com.praxis.orbit"
PROMPTS = {
    "english": [
        "The blue notebook is on the table",
        "Rahul and Priya went to Bengaluru",
        "The train arrives at six thirty in the evening",
        "I finished the first chapter and then took a short break",
        "In Python both values are equal",
        "The deadline is Friday not Thursday",
    ],
    "hinglish": [
        "Aaj ka weather kaafi accha hai",
        "Rahul aur Priya Bengaluru gaye the",
        "Kal shaam ko six thirty par train hai",
        "Maine first chapter finish kiya aur phir break liya",
        "Mera project almost complete hai",
        "Deadline Friday ko hai Thursday ko nahi",
    ],
}


def words(text):
    text = unicodedata.normalize("NFC", text).casefold()
    # Keep combining marks (e.g. Hindi vowels). Ignore apostrophes and punctuation.
    return "".join(c if c.isalnum() or unicodedata.category(c).startswith("M") else " "
                   for c in text if c not in "'’").split()


def errors(reference, actual):
    """Minimum word edits. Return substitutions, deletions, insertions."""
    hyp = words(actual)
    row = [(0, 0, j) for j in range(len(hyp) + 1)]
    for i, word in enumerate(words(reference), 1):
        prev, row = row, [(0, i, 0)]
        for j, guess in enumerate(hyp, 1):
            s, d, a = prev[j - 1]
            if word == guess:
                row.append((s, d, a))
                continue
            x, y, z = prev[j]
            l, m, n = row[-1]
            row.append(min((s + 1, d, a), (x, y + 1, z), (l, m, n + 1), key=sum))
    return row[-1]


TAGS = {
    "CALL_LATENCY", "CALL_STREAM_TTFS", "GEMMA4_GPU", "GEMMA4_CPU",
    "HYBRID_ASR", "LIVE_TURN", "LIVE_RESCORE", "LIVE_MIC_OPEN", "LIVE_MIC_CLOSED",
    "LIVE_ZERO_SIGNAL", "LIVE_MIC_RECOVERED", "LIVE_LOOP_ERROR", "LIVE_BARGE_IN",
    "LIVE_WHISPER_LAZY_READY", "LIVE_WHISPER_DECODE_FAIL", "LIVE_RING_IDLE_CLOSE",
    "MIC_RECOVERY", "VOICE_TEST_START", "VOICE_TEST_END", "VOICE_ROUTE", "VOICE_PLAYBACK", "VOICE_ROUTE_ERROR", "VOICE_GATE", "VOICE_GATE_ERROR", "WHISPER_REJECT", "WHISPER_AB", "WHISPER_AB_ERROR", "WHISPER_VAD", "WHISPER_FINAL", "WHISPER_DECODE_ERROR", "ASR_START", "ASR_OK",
    "ASR_N_BEST", "ASR_AUTO_STOP", "ASR_ERROR", "ASR_SALVAGE", "VOICE_FIX", "STT_RESULT",
}


def event(line):
    match = re.search(r"\bOrbitEval\s*:\s*([A-Z0-9_]+)\s*\|\s*(.*)", line)
    if not match or match[1] not in TAGS:
        return None
    tag, body = match.groups()
    fields = {"tag": tag}
    for pair in body.split(" | "):
        key, _, value = pair.partition("=")
        if tag.startswith("GEMMA4_") and key not in ("ttft", "total", "turn", "profile"):
            continue
        if key not in ("msg", "ex", "trace") and re.fullmatch(r"\w+", key):
            fields[key] = value.strip('"')
    return fields


def candidates(events):
    results = []
    for e in events:
        tag = e["tag"]
        if tag == "LIVE_RESCORE":
            results.append(dict(engine="live", zip=e.get("zip"), whisper=e.get("whisper"),
                                picked=e.get("picked")))
        elif tag == "LIVE_TURN":
            results.append(dict(engine="live", zip=e.get("final"), picked=e.get("final")))
        elif tag == "WHISPER_FINAL":
            results.append(dict(engine="offline", picked=e.get("text")))
        elif tag == "ASR_N_BEST":
            results.append(dict(engine="android", picked=e.get("beams", "").split(" || ")[0]))
        elif tag == "ASR_SALVAGE":
            results.append(dict(engine="partial", picked=e.get("text")))
        elif tag == "VOICE_FIX":
            if not results:
                results.append(dict(engine="unknown", picked=e.get("raw")))
            results[-1]["fixed"] = e.get("fixed")
    return results


def score(rows, key):
    pairs = [(r["reference"], r[key]) for r in rows if r.get(key) is not None]
    if not pairs:
        return None
    total = sum(len(words(ref)) for ref, _ in pairs)
    edits = [errors(ref, text) for ref, text in pairs]
    s, d, i = map(sum, zip(*edits))
    return dict(n=len(pairs), reference_words=total, substitutions=s, deletions=d, insertions=i,
                exact=sum(sum(e) == 0 for e in edits), wer_pct=round(100 * (s + d + i) / total, 2))


def report(rows):
    paired = [r for r in rows if r.get("zip") is not None and r.get("whisper") is not None]
    summary = {"attempts": len(rows), "unscored": sum(r.get("visible") is None for r in rows),
               "visible": score(rows, "visible"), "recognizer": score(rows, "picked"),
               "paired_rescores": {k: score(paired, k) for k in ("zip", "whisper", "picked")}}
    for metric in ("cpu_pct", "pss_mib"):
        values = [s[metric] for r in rows for s in r["samples"] if metric in s]
        if values:
            summary[metric] = dict(n=len(values), median=statistics.median(values), peak=max(values))
    return summary


def top_sample(line, columns, pid):
    cells = line.replace("[", " ").replace("]", " ").split()
    if "PID" in cells and "%CPU" in cells:
        columns[:] = cells
    elif columns and len(cells) >= len(columns):
        data = dict(zip(columns, cells))
        if data["PID"] == pid:
            try:
                return {"cpu_pct": float(data["%CPU"].rstrip("%"))}
            except ValueError:
                pass
    return None


def memory_sample(text):
    match = re.search(r"TOTAL PSS:\s*(\d+)|^\s*TOTAL\s+(\d+)\s+", text, re.M)
    return {"pss_mib": round(int(match[1] or match[2]) / 1024, 1)} if match else None


def find_adb():
    for path in [ROOT / "captures/platform-tools/adb.exe",
                 Path(os.getenv("LOCALAPPDATA", "")) / "Android/Sdk/platform-tools/adb.exe"]:
        if path.is_file():
            return str(path)
    return shutil.which("adb") or "adb"


def run(args):
    package = PACKAGE + (".stt" if args.test_copy else "")
    prompts = PROMPTS[args.language]
    if args.prompts:
        prompts = [s.strip() for s in args.prompts.read_text(encoding="utf-8-sig").splitlines() if words(s)]
    if not prompts:
        raise SystemExit("No reference phrases in the prompts file.")
    adb = [args.adb] + (["-s", args.serial] if args.serial else [])

    def command(*parts):
        return subprocess.check_output(adb + list(parts), encoding="utf-8", errors="replace",
                                       timeout=12, stderr=subprocess.STDOUT).strip()

    pid = command("shell", "pidof", "-s", package)
    if not pid.isdigit():
        raise SystemExit("Open ORBIT on one authorized phone and retry.")
    print(f"Connected to {package} (PID {pid}). Only test with non-private phrases.")
    if args.check:
        return
    out = ROOT / "captures" / datetime.now().strftime("stt-%Y%m%d-%H%M%S-%f")
    out.mkdir(parents=True)
    (out / "session.json").write_text(json.dumps({"package": package, "pid": pid,
        "started": datetime.now().astimezone().isoformat()}, indent=2), encoding="utf-8")
    print(f"Local results in {out}")
    stop = threading.Event()
    events, samples, rows, processes = [], [], [], []
    start = time.monotonic()

    def record(target, item):
        if item:
            target.append(dict(at_s=round(time.monotonic() - start, 3), **item))

    def monitor(process, log):
        columns = []
        first_cpu = True  # first top frame may average over the process lifetime
        for line in process.stdout:
            if log:
                record(events, event(line))
            else:
                sample = top_sample(line, columns, pid)
                if sample and first_cpu:
                    first_cpu = False
                else:
                    record(samples, sample)

    def memory():
        while not stop.is_set():
            try:
                record(samples, memory_sample(command("shell", "dumpsys", "meminfo", pid)))
            except subprocess.SubprocessError:
                pass
            stop.wait(3)

    try:
        for log, parts in [(True, ["logcat", "-v", "epoch", "-T", "1", "--pid=" + pid, "OrbitEval:D", "*:S"]),
                           (False, ["shell", "top", "-b", "-d", "1", "-p", pid])]:
            process = subprocess.Popen(adb + parts, stdout=subprocess.PIPE, encoding="utf-8", errors="replace")
            processes.append(process)
            threading.Thread(target=monitor, args=(process, log), daemon=True).start()
        threading.Thread(target=memory, daemon=True).start()
        time.sleep(1.2)  # drain logcat's initial tail before scoring
        if args.watch:
            # For remote tests, keep a bounded stream without assigning prompts by order.
            # A missed or split sentence would shift all subsequent references.
            e0, s0 = len(events), len(samples)
            end = time.monotonic() + args.watch
            print("Listening for ORBIT telemetry:", out, flush=True)
            with (out / "watch.jsonl").open("w", encoding="utf-8") as log:
                while time.monotonic() < end and not (out / "STOP").exists():
                    if processes[0].poll() is not None:
                        raise SystemExit("Logcat disconnected.")
                    new_events, new_samples = events[e0:], samples[s0:]
                    e0 += len(new_events)
                    s0 += len(new_samples)
                    for item in sorted(new_events + new_samples, key=lambda x: x["at_s"]):
                        log.write(json.dumps(item, ensure_ascii=False) + "\n")
                    log.flush()
                    time.sleep(0.3)
            return
        print("Use one utterance per prompt. Wait for ORBIT to finish speaking between prompts.")
        for index, ref in enumerate(prompts, 1):
            if input(f"\n{index}/{len(prompts)}  {ref}\nEnter to arm, q to finish: ").strip().lower() == "q":
                break
            if command("shell", "pidof", "-s", package) != pid:
                raise SystemExit("ORBIT restarted. Start a fresh run.")
            e0, s0 = len(events), len(samples)
            print("Speak now (tap the mic first if needed).")
            input("After the transcript appears or recognition fails, press Enter: ")
            time.sleep(0.45)
            batch, perf = events[e0:], samples[s0:]
            choices = candidates(batch)
            result = choices[0] if len(choices) == 1 else {}
            if processes[0].poll() is not None or not batch:
                print("No speech telemetry. Use the visible text. Check the build and adb connection.")
            if len(choices) > 1:
                print("Multiple results detected. Enter the combined transcript manually.")
            print("Recognition:", choices)
            guess = result.get("fixed", result.get("picked"))
            answer = input("Enter to accept if identical to screen, or type visible text, /miss for no speech captured, /skip if unsure: ").strip()
            visible = {"/skip": None, "/miss": "", "": guess}.get(answer, answer)
            row = dict(reference=ref, visible=visible, events=batch, samples=perf, **result)
            rows.append(row)
            with (out / "turns.jsonl").open("a", encoding="utf-8") as f:
                f.write(json.dumps(row, ensure_ascii=False) + "\n")
            print("Visible transcript:", score([row], "visible"))
            (out / "summary.json").write_text(json.dumps(report(rows), indent=2), encoding="utf-8")
    finally:
        stop.set()
        for p in processes:
            if p.poll() is None:
                p.terminate()
            p.wait(timeout=5)
        if rows:
            print(json.dumps(report(rows), indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default=find_adb())
    parser.add_argument("--test-copy", action="store_true", help="monitor the isolated Orbit STT package")
    parser.add_argument("--serial", help="adb device serial when multiple phones are attached")
    parser.add_argument("--language", choices=PROMPTS, default="english")
    parser.add_argument("--prompts", type=Path, help="UTF-8 text, one phrase per line")
    parser.add_argument("--check", action="store_true", help="verify ORBIT is running and exit")
    parser.add_argument("--watch", type=int, metavar="SECONDS", help="save timed speech events and samples without prompts")
    try:
        run(parser.parse_args())
    except (OSError, subprocess.SubprocessError) as exc:
        raise SystemExit(f"{getattr(exc, 'output', None) or exc}\nCheck adb devices and open ORBIT on your phone.")
    except (KeyboardInterrupt, EOFError):
        raise SystemExit("Stopped. Completed prompts are saved.")
