# ORBIT speech test

[Voice priorities and regression checks](VOICE_PRIORITIES.md)

## Repeat the measurement

Open ORBIT on one authorized USB debugging phone. Use a short tap on the home orb for a single voice input. A long press starts an ORBIT call. If the orb already shows a reply, the first tap may dismiss it.

Run these commands from the project folder in PowerShell with Python 3.10 or newer and Android Platform Tools.

```powershell
python benchmarks/scripts/orbit_stt.py --check
python benchmarks/scripts/orbit_stt.py
```

For the isolated test app, build with `./gradlew :app:assembleDebug -PorbitSpeechTest=true`. Verify that the APK identifies itself as `com.praxis.orbit.stt` before installing. Use `python benchmarks/scripts/orbit_stt.py --test-copy` to measure that package. The normal build still uses `com.praxis.orbit`.

Use `--language hinglish` for a separate set, or `--prompts phrases.txt` for a UTF-8 file with one reference per line. Use the phone microphone without Bluetooth for the first run. Repeat with the same phone position, prompts, environment and build for a second run. Change only one condition at a time. Include new names and times outside the initial test set.

1. Press Enter to arm a phrase. Tap the orb, wait for listening, then read the phrase once.
2. When ORBIT shows the transcript, press Enter on the laptop. Check the candidate against the displayed text. Type the actual displayed text if different. A missing log can occur even when recognition succeeds.
3. Use `/miss` if you spoke but nothing was captured. Use `/skip` for an uncertain result. Read the next phrase only after ORBIT finishes speaking.
4. Review `turns.jsonl` and `summary.json` under the new `captures/stt-*` folder. The files contain text and may include contact names. Keep them private. No microphone audio is collected by the script. ORBIT itself can store conversations or act on commands, so use fictional, non-actionable phrases.

## Interpret the numbers

- Word error rate (WER) counts substituted, deleted and inserted words per reference word. Lower is better. Case and punctuation are ignored. Different spellings, translations, and digits versus spelled-out numbers count as differences.
- Compare the recognizer and displayed text on the same scored turns. The Android candidate is its first reported hypothesis. The app can choose another hypothesis or rewrite it. Paired Zipformer and Whisper results only exist when ORBIT logs both on the same audio.
- Review names, times, dates and negations separately. A single incorrect time can matter even when WER is low.
- CPU is ORBIT process usage across cores. 100% corresponds to one busy core. PSS estimates the app's proportional share of RAM. Sampling can miss short peaks and includes other ORBIT activity. A missing metric means it was unavailable.
- Decode time excludes waiting for speech to end, model loading and subsequent corrections. To measure a repeatable baseline, compare like engines and separate cold starts.
- `--watch 90` collects filtered ORBIT speech events and process samples for 90 seconds into `watch.jsonl` without interactive scoring. Timestamps use elapsed laptop time. Match phrases manually if the recognizer misses or splits a sentence.

## Relevant code

### Whisper microphone retest (3.0.0-stt-vad2)

Use the same position and phone volume throughout. In call mode, wait until the display changes from Starting microphone to Listening. Leave one turn silent to check for false starts. Then read each of the five comparison lines separately, waiting for Listening between lines.

1. The blue notebook is on the table.
2. Rahul and Priya went to Bengaluru.
3. Rahul and Priya went to Bengaluru.
4. In Python both values are equal.
5. In Python both values are equal.

Keep a separate challenge round for quiet speech, a pause after “blue notebook”, and ordinary room noise. Do not mix those scores into the five-line baseline. Note whether each no-speech timeout occurred during a deliberate silence or while speaking.

In the test package, use `python benchmarks/scripts/orbit_stt.py --test-copy --watch 240`. Review the following fields in each WHISPER_VAD event.

- `readyMs` measures the time from the Whisper capture request to the microphone starting. It excludes any prior Android recognizer attempt.
- `onset` identifies the detector that first accepted speech. `onsetBlock` counts roughly 96 ms blocks from microphone start. Zero indicates no detected speech.
- `neuralHits` counts blocks where Silero signalled speech. An energy onset with no later neural hits deserves a manual check for unwanted background triggers.
- `gainMax` is the largest amplification factor used for detection. The Whisper decoder still receives its own separately normalized audio. `peakRms` and `noise` refer to unboosted microphone levels.
- `stop` distinguishes a pause, a manual stop, the duration cap and missing audio. A pause with Silero enabled can follow an energy onset. Cross-check STT_RESULT for the input screen and any downstream edits.

### Source map

- `input/HybridVoiceController.kt` chooses the engine. Android on-device recognition can report that the requested language is temporarily unavailable, leading to a five-minute fallback to local Whisper.
- `input/SherpaStreamingVoiceController.kt` captures audio and detects speech boundaries for offline Whisper. Inspect `WHISPER_VAD` and `WHISPER_FINAL`.
- `input/TwoStageEndpointPolicy.kt` applies to the separate live Zipformer path. Its thresholds do not govern Whisper-only capture.
- `voice/VoiceTranscriptNormalizer.kt` and `execution/InnerCircleContactCorrector.kt` can change a correct result. Compare `VOICE_FIX` with the engine output and check the `surface` field.

## V09 gallery intent checks

Use [the 37 spoken scenarios](../benchmarks/datasets/orbit_voice/v09_scenarios.csv) in VAD18 isolated direct mode. Start a new session with both private flags enabled. Confirm quiet=true and direct=true before speaking. Read the utterance column only. Wait for Listening between lines.

| Expected | What to check |
|---|---|
| NONE | No MEDIA_SEARCH classification. Other non-media routes are allowed. |
| VISUAL | MEDIA_SEARCH for an explicit picture or video request. |
| OTHER_MEDIA | MEDIA_SEARCH for a file or audio request. No gallery context. |

The phone logs VOICE_ROUTE with dryRun=true. It classifies the transcript without loading photos, opening files or performing actions. Media subtype checks run in MediaIntentTest. For each spoken turn compare the WHISPER_FINAL text with the prompt before judging the route. Record missing transcripts and retries separately.

| Round | Scenario IDs | Purpose |
|---|---|---|
| 1 | 01, 02, 03 | Same city in a story, weather question and photo request |
| 2 | 13, 16, 17, 34 | Negation and a change of mind |
| 3 | 21, 22, 23, 37 | Similar words and business vs personal search |
| 4 | 07, 08, 09, 10 | Relative dates with and without media intent |
| 5 | 25, 27, 28, 33 | Objects, documents, audio and idioms |

Run the remaining rows for extended coverage. For microphone robustness, repeat a matched round with a fan, softer speech or a one-second pause. Change one condition at a time. A silent background trial should yield no accepted transcript or route.

## Restricted conversation and RAM monitoring

VAD19 in the isolated STT package uses the private file `files/restricted_voice_test` on startup. Restart the app after changing that flag. Check for the Restricted conversation screen before testing. Start conversation opens an in-app microphone session. Local chat has no registered tools. Explicit photo queries search the existing on-device index and show up to three eligible thumbnails. There is no gallery launch, external handoff or post-call memory extraction from this path. A zero count can reflect incomplete indexing, filters or inaccessible files.

Run `python benchmarks/scripts/orbit_stt.py --test-copy --watch 1800` with the appropriate adb path and serial. Alongside it run `python benchmarks/scripts/orbit_device_ram.py SESSION_FOLDER ADB_PATH SERIAL`. Create an empty STOP file in the session folder after allowing 15 seconds of idle sampling after hang-up. Run `python benchmarks/scripts/orbit_ram_summary.py SESSION_FOLDER`. Keep raw logs local, as they include transcripts.

Use the resulting ram_summary.csv for build comparisons. App PSS apportions shared pages. RSS counts each resident page in full. Both are in MiB. Device available memory includes reclaimable pages. Samples are not continuous peaks. Turn windows are estimated from audio duration and decode time to the last playback callback. Match model state, device, input, test order and background workload across builds. Report first-session loading separately when possible.
