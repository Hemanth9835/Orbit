# Orbit voice priorities through VAD11

Scope covers speech capture, call responses, action routing and testing. IDs stay stable across builds. Update evidence after each run. Keep untested issues open and record why any priority changes. The verification checks below are proposed criteria.

| ID | Priority | Issue and latest evidence | Status and next verification |
|---|---|---|---|
| V01 | P0 | Keep unintended speech from triggering actions. TV dialogue entered tool mode. No execution confirmed. | Partial. VAD9 accepted all 5 enrolled test phrases and rejected one low-similarity segment. No labelled second-speaker control. Quiet test mode bypasses the assistant and post-call writes. Test background speakers and TV with harmless requests. Check for tool calls, writes and outgoing actions. Verify intentional requests still work. |
| V02 | P0 | Reject noise and sound descriptions. VAD8 generated responses to five labels before or between scored turns and one after the retry. | Partial. VAD10 rejected three noise events after successful re-enrollment with no extra text. VAD9 rejected 12 noise or empty results in two quiet calls. No extra accepted transcripts. Repeat fan, footsteps, fridge, typing, handling and throat clearing. Require zero unintended responses. Count audio detections separately. |
| V03 | P0 | Detect speech boundaries. Earlier builds missed starts, merged turns and recorded up to 26 s. VAD8 cut the long sentence at a pause and waited too long on short speech. | Partial. VAD11 guarded calls wait 18 quiet blocks after every clause. Device retest pending. VAD10 recorded two incomplete long-line attempts before the complete version. VAD9 kept the paused long sentence together and retained Tuesday. Verify the extra silence delay during normal calls. Test short, long and paused speech and immediate replies after Orbit finishes talking. Check starts, endings, split and merged turns. |
| V04 | P0 | Whisper accuracy across varied speech. VAD8 Set A had 4/8 exact first attempts. VAD7 paired padding tests showed equal overall word error rates. | Open. Compare the same prompts at normal, soft and fast speeds, reporting misses and retries separately. |
| V05 | P0 | Numbers, times, negation and self-correction. Both train times became 615 and Tuesday disappeared. | Open. Verify the final intended value in the transcript and proposed task. Check ambiguous values before acting. |
| V06 | P0 | First visible reply under 2 s consistently. VAD8 had 7/8 under 2 s with a warm model, including an incomplete reply. | Partial. Test cold app starts, fresh calls, warm follow-ups and tool mode separately. Report first token, first draw and correctness per turn. |
| V07 | P0 | Native stability. Earlier Whisper null recognizer and LiteRT callback crash. Lifecycle changes shipped. No crash in the VAD8 run. | Monitoring. Stress cancellation during startup and decode, repeated call starts and stops, and background/resume. Check Android exit history. |
| V08 | P1 | Indian names, locations and contact correction. Rishabh became Rishab. Early builds inserted unrelated contact labels or changed equal to SQL. | Open. Test similar names, ordinary words and explicit contact commands on both microphones. Track raw and corrected text. |
| V09 | P1 | Gallery opened on plain location statements. The location-only rule remains in PhoneContextQueryEngine.kt. | Open. Compare plain statements, explicit media searches and unrelated place questions. |
| V10 | P1 | Voice playback latency. Set A had 3/8 playback callbacks under 2 s. | Partial. Track first spoken phrase separately from first text. The callback estimates playback, not acoustic onset. |
| V11 | P1 | Unnecessary tool activation and context overhead. A misheard book triggered a 4 s model delay in VAD3. Tool matching and context selection changed. | Partial. Verify ambiguous words, legitimate commands, personal context and tool-switch latency. |
| V12 | P1 | Extended stability and microphone coverage. Recent testing focused on phone-mic calls. | Pending. Repeat home orb, headset, phone mic, long calls, offline fallback and route changes. Low-level crashes remain V07. |
| V13 | P2 | CPU and memory optimization. Earlier samples were app-wide and taken under different conditions. | Open. Compare matched input, model state and measurement windows. Check sustained memory growth. |

## Implemented safeguards to keep testing

Streaming subtitles, latency events, playback callbacks, early model loading, parallel context retrieval, contact preloading, duplicate correction removal, microphone gain controls and isolated test installation are in place. Keep them in regression tests. Success on a single run does not close a reliability issue.

## Test coverage

Keep a fixed comparison subset alongside rotating prompts. Set A ran on VAD8. Sets B through F remain unverified here. Distinguish strict word error rate, meaning, action correctness, noise responses and stability. Report first attempts separately from retries. Set A and the old three-sentence suite have different difficulty.

[Test guide](SPEECH_TEST.md) · [Prompt bank](../benchmarks/datasets/orbit_voice/test_cases.csv) · [VAD4 comparison](../captures/Orbit-STT-VAD4-results.md) · [VAD8 results](../captures/stt-20261225-124315-261544/results.md)

## VAD9 microphone test

The isolated Orbit STT call uses a spoken reference phrase, "Please learn my voice for this call". The voice vector is held in memory until hang-up. Speaker similarity is an experimental filter, not authentication. Quiet trials bypass replies, routing and post-call persistence. They cannot establish safety of live tool execution or V06 and V10 timing.

Build input for the speech test variant is [WeSpeaker English ResNet34 LM](https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/wespeaker_en_voxceleb_resnet34_LM.onnx) at captures/voice-assets/voice_en.onnx. SHA-256 ce2c5db3fb2c438f1d58de35577c951bc27ea0d41ef74968de4a480a1a59e39b. No voice reference is bundled.

Local verification passed 14 gate, noise and similarity tests and 5 monitor tests after restoring the short-fragment pause allowance. All other priorities retain their prior status.

[Kitchen test results](../captures/stt-20261225-133017-765081/results.md) - Two completed quiet calls, five enrolled phrases, four exact and one added word. Three pre-enrollment attempts were blocked after a new call began. Keep V01-V03 open.

## VAD9 follow-up · 25 December 2026 · 17:17 local

Quiet mode. [Private run folder](../captures/stt-20261225-171730-799078/). All thirteen priorities retained.

**V01 · Trial 1.** Enrollment succeeded on the first recorded attempt. All three utterances passed the 0.45 gate, in order 0.71781, 0.57479 and 0.57525. User confirmed all three lines were theirs, including an imitation on the middle line. False rejects 0/3. No independent speaker trial, so false accepts cannot be scored. The middle and final scores differ by less than 0.001. Two of three lines had transcription errors. No further transcript appeared before hang-up, but dialogue playback was unconfirmed. No live action test.

**V02 - Trial 1, inconclusive.** Quiet call 2 started but never logged enrollment in the observed window. Two noise results and two needs_reference decisions, zero accepted lines. Do not count this as successful noise suppression. Events stopped for over a minute with the process alive. Check enrollment and rearming under V01/V03.

**VAD10 recovery build - local checks.** VAD9 recorded 111 seconds without another completed frame window after needs_reference before hang-up. Root cause unconfirmed. VAD10 adds a 2.5 s guarded frame deadline, stopped-event rearm, mute cancellation and an 8 s inactivity watchdog. All 14 gate tests and 5 monitoring tests passed. They do not exercise Android hardware stalls.

**VAD10 V02 retest - passed this run.** Deliberate wrong phrase rejected at 133.39 s, enrollment succeeded at 142.39 s in the same call. Three noise rejections and no unintended transcript through 186 s. User confirmed no extra text. Hardware stall recovery not forced. [Run](../captures/stt-20261225-173929-266503/).

**VAD10 V03 retest - partial.** New quiet call enrolled without retry. Soft start and short ending exact. The two-pause sentence produced two partial transcripts before one complete version. User saw all three complete. No watchdog event. Keep V03 open for repeated pauses and normal call testing. No change to V04-V13.

**VAD11 V03 local regression.** 15/15 standalone JUnit gate tests passed. Previously a resumed turn could end after 7 blocks (672 ms). Guarded calls now tolerate 17 quiet blocks repeatedly and stop at 18 (1728 ms). Check added latency and merged turns on device. Other input modes unchanged.
**VAD11 V03 installed and simulated.** Signature matched VAD10, in-place install verified 3.0.0-stt-vad11. Synthetic detector replay (benchmarks/voice_checks/Pauses.java), 2 clause lengths x 9 pause lengths (864-1632 ms), two pauses each. Legacy rule would split 18/18, guarded 0/18. Endpoint after 1728 ms quiet. Real microphone pending.
**VAD11 V01/V02 isolated controls.** Same, orthogonal and zero vectors classified as expected (3/3). Six noise labels stripped, spoken text preserved (benchmarks/voice_checks/Noise.java). No real TV, second speaker, room audio or downstream action checks in this run.
