# Orbit voice priorities through VAD20

Scope covers speech capture, call responses, action routing and testing. IDs stay stable across builds. Update evidence after each run. Keep untested issues open and record why any priority changes. The verification checks below are proposed criteria.

| ID | Priority | Issue and latest evidence | Status and next verification |
|---|---|---|---|
| V01 | P0 | Keep unintended speech from triggering actions. TV dialogue entered tool mode. No execution confirmed. | Partial. VAD9 accepted all 5 enrolled test phrases and rejected one low-similarity segment. No labelled second-speaker control. Quiet test mode bypasses the assistant and post-call writes. Test background speakers and TV with harmless requests. Check for tool calls, writes and outgoing actions. Verify intentional requests still work. |
| V02 | P0 | Reject noise and sound descriptions. VAD8 generated responses to five labels before or between scored turns and one after the retry. | Partial. VAD10 rejected three noise events after successful re-enrollment with no extra text. VAD9 rejected 12 noise or empty results in two quiet calls. No extra accepted transcripts. Repeat fan, footsteps, fridge, typing, handling and throat clearing. Require zero unintended responses. Count audio detections separately. |
| V03 | P0 | Detect speech boundaries. Earlier builds missed starts, merged turns and recorded up to 26 s. VAD8 cut the long sentence at a pause and waited too long on short speech. | Partial. VAD11 guarded calls wait 18 quiet blocks after every clause. One live two-pause line exact. Soft onset and short ending still open. VAD10 recorded two incomplete long-line attempts before the complete version. VAD9 kept the paused long sentence together and retained Tuesday. Verify the extra silence delay during normal calls. Test short, long and paused speech and immediate replies after Orbit finishes talking. Check starts, endings, split and merged turns. |
| V04 | P0 | Whisper accuracy across varied speech. VAD8 Set A had 4/8 exact first attempts. VAD7 paired padding tests showed equal overall word error rates. | Open. Compare the same prompts at normal, soft and fast speeds, reporting misses and retries separately. |
| V05 | P0 | Numbers, times, negation and self-correction. Both train times became 615 and Tuesday disappeared. | Open. Verify the final intended value in the transcript and proposed task. Check ambiguous values before acting. |
| V06 | P0 | First visible reply under 2 s consistently. VAD8 had 7/8 under 2 s with a warm model, including an incomplete reply. | Partial. Test cold app starts, fresh calls, warm follow-ups and tool mode separately. Report first token, first draw and correctness per turn. |
| V07 | P0 | Native stability. Earlier Whisper null recognizer and LiteRT callback crash. Lifecycle changes shipped. No crash in the VAD8 run. | Monitoring. Stress cancellation during startup and decode, repeated call starts and stops, and background/resume. Check Android exit history. |
| V08 | P1 | Indian names, locations and contact correction. Rishabh became Rishab. Early builds inserted unrelated contact labels or changed equal to SQL. | Open. Test similar names, ordinary words and explicit contact commands on both microphones. Track raw and corrected text. |
| V09 | P1 | Gallery opened on plain location statements. VAD18 requires a media request before matching locations or dates. | Partial. 64/64 offline checks passed. 6/7 intended media decisions on first spoken attempts, 7/7 with retries. See the [scenario bank](../benchmarks/datasets/orbit_voice/v09_scenarios.csv) using the [isolated guide](SPEECH_TEST.md). VAD19 displays local thumbnails only. Relevant Bengaluru result verified. Kochi returned none. VAD19 r2 passed single-match duplicate prevention. Multiple-match pagination remains open. |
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
**VAD11 live · 27 Dec · 14:46 quiet session.** V01 enrollment accepted at 39.656 s. V03 soft start produced only “Peaceful to them” (3.3 s). First attempt incomplete. Audio loss vs transcription error unresolved.
**V03 repeated pauses.** One exact 8.5 s transcript at 62.453 s, no split or retry. Next clip classified as noise at 66.266 s. Verify short ending.
**V03 short ending.** No standalone Nearly done. The next accepted clip included test instructions, so the short line is unscored. Two noise decisions are unlabelled, not verified rejections.
**V03/V04 garden retry.** Normal transcript exact at 104.031 s. Soft transcript at 109.672 s retained both ends but substituted Garmel works for garden looks (2/5 words wrong). Both clips 4.4 s.
**V01/V03 short retry.** Next clip at 116.281 s was rejected by speaker matching (0.445 vs 0.450 minimum, 31 neural hits). No transcript available. Cannot attribute to endpointing or verify speaker from telemetry alone.
**V03 short recovery.** Nearly done accepted intact at 126.219 s (3.6 s). Rejected clip before it remains unlabelled. Do not count as confirmed first-attempt success.
**V03 user check.** User reported no perceived cutoffs and read all three retry lines. Logs confirm both intended boundaries on the pause line, but soft recognition remains unreliable.
**V01 at 180.281 s.** No reference available. Clip excluded from speaker comparison pending re-enrollment.
**V01 re-enrollment.** Reference accepted at 218.531 s, coffee line exact at 226.391 s. Second source unavailable, so V01 remains open.
**V02 noise window through 266 s.** Five noise rejections and one speaker rejection after coffee, no accepted text. User saw no text or session ended. Positive control missing, so no pass yet.
**V02 control retry / V01.** Previous quiet session ended at 284 s. Fresh session at 287 s detected audio but repeatedly returned needs_reference through 329 s. No scored speech before enrollment.
**V04–V06 offline measurement checks.** Monitor unit suite passed (word edits, misses, pipeline, alternate engines, Android stats). Instrumentation only. No new recognition or first-token timing claim.
**V05 offline.** DateTimeResolverTest 2/2 passed. Live number and correction handling still open.
**V01/V02 interrupted.** User reported background interference and trouble with the enrollment phrase. No further retries requested. V01 requires voice (not join). Direct transcription to be tested separately.
**VAD11 V08 offline JVM** voice.VoiceOnTheFlyCorrectionTest. OK (3 tests). No device routing, action or playback timing verified.
**VAD11 V10 offline JVM** voice.VoiceResponseFormatterTest. OK (1 test). No device routing, action or playback timing verified.
**VAD11 V11 offline JVM** intelligence.FastIntentRouterTest. OK (2 tests). No device routing, action or playback timing verified.
**VAD11 V07/V12/V13 observation.** Quiet session starts 3, ends 2, recovery events 0. App PSS 2056.4 to 1734.2 MiB, includes model loading. Monitoring stopped before final hang-up. No matched comparison, headset, native stress or V06/V10 reply timing in quiet mode.

## VAD12 direct transcription trial

The isolated STT package requires both private flags `files/quiet_voice_test` and `files/direct_voice_test` at session start. With both enabled, the UI says “Listening - transcript only”. No enrollment, speaker verification, assistant, actions or post-call writes. Background voices may appear in transcripts. Remove the direct flag before speaker tests and both flags after testing. V01 remains open. VAD12 initial offline build blocked by unavailable AndroidX annotation artifact.
**V09 isolated classifier reproduction.** PhoneContextQueryEngine.classifyQuery returned MEDIA_SEARCH for both the Bengaluru statement and weather question (2 false positives), and for an explicit photo search (correct). Nearly done returned null. No gallery launched. Open.
**VAD12 build.** Dependency retry succeeded, debug APK assembled in 2m 47s.
**VAD12 27 Dec 15:05 preflight.** Verified 3.0.0-stt-vad12, quiet and direct flags, monitor attached. V01 speaker matching bypassed, remains open.
**V01 isolation check.** Session started at 24.593 s with quiet=true and direct=true. UI wording transcribed at 31.468 s without enrollment. Source unknown. Exclude that segment from silence scoring.
**V02 window control.** Silence timeout at 42.640 s. Exact window transcript at 51.172 and 60.156 s, noise filtered at 54.859 s. Repetition source unverified.
**V02 follow-up.** Standalone the at 89.468 s and third exact window line at 95.984 s. No labelled audio for the fragment. V02 open.
**V03 direct.** Garden line exact at 126.984 s. Noise rejection at 130.484 s followed by incomplete bridge line at 137.922 s (first clause missing, worked for walked). Rejected audio content unknown.
**V02/V03 user report.** First two window readings intentional. UI showed Captured only. User reported three complete readings. Log at 147.031 s included Nearly done plus question wording. Short phrase retained, standalone result unscored. UI excluded direct status label.
**V03 retry / V04–V05 Set B.** 230.250 s full two-pause line, worked for walked. 237.187 s Mira for Meera, Mihir correct. 242.843 s bus line became 1,4,0,7 with extra digit and missing context. No actions.
**V05 negation at 251.093 s.** I felt the slides but not the report. Negation retained, finished became felt. 0/4 exact across this mixed retry and Set B sample. V06/V10 assistant latency unavailable in transcript-only mode.
**V07/V08.** No freeze reported. Two logged sessions ended, only one restart observed, so rapid cancellation coverage incomplete. At 314.078 s both names became Mita. V13 caption build attempt failed, diagnosis pending.
**V07/V09 verification.** PID 918 unchanged, most recent exit reason package update. Offline classifier replay again misrouted statement and weather question to MEDIA_SEARCH. Explicit media and neutral controls correct. No gallery launched.
**V10/V11 isolated JVM replay.** Three formatter and fast-router checks passed. No real execution, playback timing or model-switch measurement.
**V12/V13 VAD12 phone mic.** First session 269.6 s, PSS 1522.7–1688.1 MiB and mean sampled CPU 91.2% (app-wide). No matched baseline. Route changes, headset, long run and offline fallback remain open.
**VAD13 caption build.** Packaging retry successful in 34 s. Only transcript display and test version changed.
**VAD13 preflight.** Matched signer, installed in place. 3.0.0-stt-vad13 verified, both flags enabled, monitoring connected.
**VAD13 V02–V04.** Quiet and direct confirmed. Window exact at 28.594 s. One noise rejection. Full 8.6 s two-pause transcript at 42.328 s, range for rain. No split.
**VAD13 V05/display.** My bus number is 407 at 59.640 s, correct value after VAD12 error. Two noise rejections overall. User confirmed persistent subtitles. Session ended at 72.750 s. 3 distinct target transcripts, 1 verbatim after punctuation/case normalization, 2 meaning-correct including numeric formatting. No assistant latency or speaker isolation tested. Direct and quiet settings remain enabled for isolated testing.
## VAD14 direct mode

70 Hz high-pass, shorter decoder tail only, weak fragment filtering and second-pass agreement for detected numbers and correction cues. A mismatch requests repetition. Both passes use the same model and can agree on an error. V01 remains bypassed in direct tests.

**VAD14 local.** 19 standalone gate tests passed including fragment, rumble, number and polarity checks. No claim of live ASR accuracy.
**VAD14 build.** Isolated debug APK assembled successfully in 2m 47s.
**VAD14 preflight 27 Dec 15:18.** Signature matched, installed in place and verified version 3.0.0-stt-vad14. Both flags present, monitor attached.
**V02 at 56.828 s.** Direct and quiet verified. First 15 s without accepted words. Six noise rejections after silence timeout, awaiting spoken control.
**V02 regression at 64.031 s.** Accepted acoustic annotation (breathing deeply). Existing filter handles breathing only without the adverb. Keep open.
**V02 control at 77.750 s.** Window exact. Eight noise rejections and one accepted breathing annotation before the control.
**V02 user check.** Only window sentence seen on screen, but logged acoustic annotation counts as false acceptance.
**VAD15 local.** 20 standalone gate tests passed including breathing labels, fragment, rumble, number and polarity checks. No claim of live ASR accuracy.
**VAD14 V04–V05.** Two-pause sentence exact at 137.906 s (VAD13 range error absent). Mira and Mihith for Meera and Mihir at 146.187 s. Bus 407 correct at 158.937 s. No evidence for reliable name improvement.
**VAD14 V05 at 169.516 s.** I finish the slides but not the report. Negation preserved, past tense lost. Four readings confirmed. Decode time 973 ms for bus and 1300 ms for negation including verification. Keep V04/V05 open.
**VAD15 build.** Assembled in 1m 58s. Added breath annotation filtering without suppressing ordinary unbracketed speech.
**VAD15 preflight.** Signature matched. Updated in place, verified 3.0.0-stt-vad15 and both quiet/direct flags. Monitor connected.
**VAD15 V02.** Confirmed quiet/direct. Two rejected noise clips and zero accepted words before exact window control at 42.953 s. One trial, no proof the same annotation recurred.
**VAD15 V05 at 54.156 s.** My bus number is 407. Correct digit sequence, format normalized, not verbatim.
**VAD15 V04/V05 at 67.219 s.** Slides line exact including finished and not. Three intended lines, 2/3 verbatim after punctuation/case normalization and 3/3 meaning-correct with digits. Whisper decode including checks 454/1251/1192 ms, not reply latency. Names, real disagreements and wider noise conditions still open.
**VAD15 user confirmation.** No extra words or repeat prompts seen. Monitor totals 7 noise decisions, 3 final transcripts, 0 session ends. Isolated direct mode left enabled. Monitoring stopped.
**VAD15 fresh conversational round · 27 Dec 15:26.** Version and both isolation flags verified, monitor attached.
**V08 names 1 at 93.625 s.** Kavya and Nikhil met at the bookstore. Exact, both names correct.
**V08 names 2–3.** Shreya became Straya (107.781 s), then a trail (116.093 s, additional clip excluded). At 126.109 s Arjun was missing, Vaishnavi retained with extra the. First attempts 3/5 names, 1/3 complete lines exact.
**V05 table.** New session 167.437 s. Ambiguous opening clip “Go 8” at 173.765 s, then correct “Our table number is 208” at 181.515 s. Do not count as verified first-attempt success.
**V05 time and price.** Movie time correct as 7.45 (197.718 s). Amount correct at 208.109 s, but “The tickets cost” became “It costs”. All three values appeared. No downstream parsing tested.
**V05 user confirmation.** Table line spoken twice. First attempt incorrect (Go 8), retry correct. First-pass values 2/3, after retry 3/3. No repeat prompt, so the agreement check missed the first error.
**V05 corrections 1–2.** Saturday corrected to Sunday at 264.203 s, exact ignoring punctuation and case. At 277.625 s “We need 15 chairs, not 50.” Both quantities and negation preserved.
**V05 correction 3.** At 292.781 s “It's platform for actually platform 6”. Four became for. All three final choices present, 2/3 complete corrections preserved, no repeat prompt reported. Transcript-only, no actions. V02, V04, V05 and V08 remain open.
## VAD16 isolated name and number checks

Direct mode compares two Whisper inputs for likely names, numeric slots and corrections. Prefer an alternate name only with matching surrounding words. No contact reads or inserted names outside the two hypotheses. Ask for repetition on suspect fragments, ambiguous numeric slots and disagreements. Same-model agreement can still be wrong. Extra decoding adds latency. Speaker verification remains bypassed in this trial.

**VAD16 local attempt 1.** 24/25 passed. Valid Mira changed to Meera when the alternate spelling was in the name list. Do not install this build.
**VAD16 local.** 25 standalone gate tests passed including name selection, numeric disagreements, clipped numbers, fragment, rumble, number and polarity checks. No claim of live ASR accuracy.
**VAD16 Android build classes.** 25/25 JUnit checks passed with compiled app classes first on classpath, including vowel-only spelling preservation.
**VAD16 assembly.** Debug build successful in 2m 45s. Spelling fix verified in the compiled classes.
**VAD16 preflight · 27 Dec 15:36.** Matched signature, in-place install verified 3.0.0-stt-vad16. Quiet and direct flags present. Monitor attached.
**V16 V08 lines 1–2.** Quiet/direct confirmed. Kavya and Nikhil exact, reviewed (1354 ms). Shreya became strayer, ran into became ran it to, context missed the review trigger (666 ms).
**VAD16 V08 line 3.** Arjun retained, Vaishnavi became Vaishnam. First readings 3/5 names, 1/3 exact lines, unchanged aggregate vs VAD15.
**VAD16 V05 lines 1–2.** Correct 208 first attempt (Our became are). Platform 4 corrected to 6, both digits preserved. VAD15 first attempts lost 208 and platform four.
**VAD16 V05 lines 3–4.** 15 chairs, not 50 retained. An uncertainty event at 207.047 s on the deliberate Go eight challenge (no raw text available). Extra Great at 212.297 s, source unconfirmed. This tests caution on a short utterance, not detection of all actual numeric mistakes.
**VAD16 V05 user confirmation.** Repeat prompt seen, no retries requested. Three complete numerical test lines preserved intended values. Go eight deliberately spoken, not a natural ASR error. Names and numeric detection stay open.
**VAD16 fresh line 1.** My friend Shreya was transcribed as My French Mayor. Shreya missed again.
**VAD16 fresh lines 2–3.** Vaishnavi and Rohan exact. 2/3 fresh names. Train became drain. 615 and 650 retained in order with not, no time parsing tested. No alternate selected for the three lines.
**VAD16 closeout.** User confirmed fresh lines with no prompt. Across session 9 reviewed clips, 0 alternate selections, 1 repeat request. Mean reviewed decode 1144 ms. Name gain not demonstrated. Need stronger speech recognition candidates. Direct mode remains enabled.
## VAD17 direct review

VAD16 logged selection only. It retained agreeing numeric readings by design, skipped a misheard ran into trigger and required one known alternate name with three matching context words. Exact causes of individual rejected alternatives cannot be recovered. VAD17 records reviewReason and slowReason, expands name triggers, handles leading articles and two-word context in strong positions, and retries eligible direct clips up to 12 seconds at 92% speed. No contacts accessed. Extra decode time and false substitutions remain risks.

**VAD17 local.** 30 standalone gate tests passed including name selection, numeric disagreements, clipped numbers, fragment, rumble, number and polarity checks. No claim of live ASR accuracy.
**VAD17 Android classes.** 30/30 JUnit checks passed using compiled app classes first.
**VAD17 APK build.** Assembled successfully in 2m 37s.
**VAD17 installation check.** APK signer matched VAD16. Android approval pending, installed version still VAD16. Live VAD17 results pending.
**VAD17 preflight · 27 Dec 20:02.** Previous logcat disconnected. Verified installed 3.0.0-stt-vad17, quiet and direct flags present, fresh monitor connected.
**VAD17 V08 line 1.** Quiet/direct session confirmed. Kavya and Nikhil exact at 97.750 s. First two passes agreed, slow pass selected a name match. 1545 ms vs VAD16 1354 ms. Raw candidates unavailable.
**VAD17 V08 line 2.** Shreya and full line exact at 111.907 s. Slow pass selected name_match after same_words. VAD16 missed Shreya and skipped review. 1347 vs 666 ms.
**VAD17 V08 line 3 and comparison.** User confirmed three readings. Arjun exact, Vaishnavi became Vaisnavi at 130.688 s. All three passes agreed. 1576 vs 1097 ms. Exact names 4/5 vs VAD16 3/5, exact sentences 2/3 vs 1/3. Two slow alternatives selected vs zero. Mean decode 1489 vs 1039 ms. Single matched set, V08 open.
**VAD17 fresh names · 27 Dec 20:05.** Verified VAD17, quiet and direct flags. New monitor connected. Score exact spellings on first readings, compare with prior VAD17 4/5, 1489 ms.
**V08 fresh 1.** Quiet/direct confirmed. Aditi and Farhan picked up breakfast. Exact 2/2, 1076 ms, first two passes agreed, slow pass skipped.
**V08 fresh 2.** Srinivas became Shrinivas, a spelling variant counted as a strict miss. All passes agreed, 1587 ms.
**V08 fresh 3.** Devika became They because. Pranav exact. Both alternatives failed the single-name check. 1/2, 1328 ms.
**VAD17 comparison.** Three readings confirmed. Fresh vs prior VAD17 exact names 3/5 vs 4/5, exact lines 1/3 vs 2/3, mean decode 1330 vs 1489 ms, alternate selections 0 vs 2. Different prompts, small samples. V08 open.
**Additional clip at 111.079 s.** Devika and Pranav both exact, 1568 ms. Separate later capture excluded from first attempts. With that capture 4/5 names matched. Monitoring stopped.
**V09 VAD18 monitor.** Added VOICE_ROUTE to the isolated monitor. All five Python telemetry regression tests passed.
**V09 VAD18 first compiled run.** Build succeeded. 27/27 focused checks and 34/37 scenario checks passed. False media routes on 16 (switch to weather), 25 (picture frame) and 33 (big picture). Held installation pending fixes.
**V09 compiled classifier.** 64/64 cases passed. 15 ordinary or negative queries avoided media, 8 explicit visual requests retained it, 4 file/audio searches avoided gallery context, plus 37 CSV scenarios.
**VAD18 package.** Rebuilt successfully, VAD17 signer matched. USB device absent on initial install attempt. No device results yet.
**V09 monitor regression.** 6/6 passed. Mock VOICE_ROUTE preserved null, media and briefing outcomes plus dryRun=true.
**VAD18 preflight.** Reconnected, updated in place and verified 3.0.0-stt-vad18. Direct and quiet flags present, monitoring attached.
**V09 live 01.** Both sessions quiet/direct. An unscored Mmm appeared in the first brief session. In the second, the Bengaluru story had an extra In but correctly produced null, dryRun=true.
**V09 live 02.** Bengaluru weather question exact, null route as expected. No media retrieval.
**V09 live 03.** First clip photos from Bengaluru lacked the request verb, null as designed for fragments. Next clip Show me the photos from the angular row yielded MEDIA_SEARCH, dry run. Place misheard, so location accuracy failed. Not a clean first-pass success.
**V09 live 03 additional clips.** Bangalore Road at 159.234 s and Bangalore at 169.016 s both logged MEDIA_SEARCH. Last reading preserved the intended city via its alias. Repeats excluded from first-attempt scoring.
**V09 live 23.** Photo studio search excluded twice. Gotchi on first reading, Kochi on second. Both null routes as expected.
**V09 live 37.** Show my photos from Kochi exact. MEDIA_SEARCH selected in dry run, unlike the photo studio request.
**V09 live 13.** Negation retained and media suppressed. Goa misheard as go up. Null route, dry run.
**V09 live 13 retry and 16.** Second negation still misheard Goa but remained null. Delhi photos changed to weather at 294.656 s, null as expected despite daily for Delhi. No actual weather lookup or gallery action tested.
**V09 closeout.** User confirmed all seven prompts. Correction retry at 335.578 s also null. Kochi photo request correctly selected MEDIA_SEARCH at 237.703 s. User heard no replies and saw no pictures, expected with quiet=true, direct=true and dryRun=true. No gallery retrieval, display, assistant reply or TTS verified. V09 remains partial.
## VAD19 restricted conversation

Isolated package only. The private restricted_voice_test marker selects an in-app screen with local tool-free replies and up to three read-only thumbnails. No real calls, messages, task writes, contact resolution or post-call persistence from restricted turns. The previous direct mode remains available after marker removal and app restart. Use non-private tests. Never infer gallery access from a route alone.

**VAD19 monitor.** 6/6 Python checks passed after adding speech playback and route error events.
**VAD19 device preflight.** Microphone and image permissions granted, local model directory and photo index present. No user images copied.
**VAD19 compiled routes.** 22 restricted cases plus 64/64 cases passed. 15 ordinary or negative queries avoided media, 8 explicit visual requests retained it, 4 file/audio searches avoided gallery context, plus 37 CSV scenarios.
**VAD19 assembly.** Restricted conversation build succeeded in 4m 14s.
**VAD19 preflight.** Signature matched and verified installed 3.0.0-stt-vad19. Restricted marker present. PID 12117 monitored, PSS 1328.4 MiB at 12.672 s. Device RAM monitoring added.
**VAD19 V09 story.** Restricted=true, tools=false. Rahul misheard, Bengaluru retained. CHAT generated in 777 ms, 0 images. Playback callbacks at 79.578–83.688 s. App PSS 1727.8 MiB near reply.
**VAD19 story confirmation.** User heard the answer and saw no photos.
**VAD19 story repeat.** Exact Bengaluru story at 91.156 s, CHAT 649 ms, zero images, playback completed.
**VAD19 V09 Kochi.** Exact input selected PHOTOS in 160 ms, 0 thumbnails. No unrelated fallback. First RAM report validated, chat peaks 1727.8 and 1729.3 MiB PSS.
**VAD19 second photo request.** Bengaluru transcribed Bangeluru, PHOTOS returned one local preview in 132 ms and playback completed. Visual relevance requires user check.
**VAD19 Kochi confirmation.** User heard a reply but saw no matching photos. Peak sampled PSS 1749.7 MiB for this query.
**VAD19 extra request at 177 s.** Other photos request returned one preview and spoken reply. No pagination or exclusion of previously shown photos. Cannot verify uniqueness from the count.
**VAD19 studio.** Kochi misheard as and go check, but photo studio routed to local chat, zero previews, 836 ms.
**VAD19 negation.** Exact Goa negation routed to chat, zero previews, 968 ms. Tools false on both turns.
**VAD19 user check.** Bengaluru preview relevant but repeated on request for other photos. No new photos for the studio and negation controls. Repeated results unresolved.
**V13 VAD19 session 1.** PSS mean 1718.1 MiB, peak 1749.7 (46 samples over 181.5 seconds). Idle mean 1411.7 MiB. After hangup 1737.9 MiB mean first 17.7 s. Minimum available device RAM 2352.7 MiB of 11214. No leak conclusion from one session. Full post-call 29.6 s mean 1734.8 MiB. Summary in captures/stt-20261227-205913-452889/ram_summary.csv.
**VAD19 repeat fix.** Two session tests plus 22 restricted cases plus 64/64 cases passed. 15 ordinary or negative queries avoided media, 8 explicit visual requests retained it, 4 file/audio searches avoided gallery context, plus 37 CSV scenarios.
**VAD19 r2.** Build succeeded, signed update installed in place. New app process and restricted flag verified. App and device RAM monitoring started.
**VAD19 r2 pending.** No recorded restricted session start or route in the 21:07 capture. Both monitors exited. Restart monitoring before the Bengaluru / Show me more retest. No scored r2 memory comparison yet.
**VAD19 r2 preflight · 28 Dec 02:55.** Installed package SHA-256 matched Orbit-STT-VAD19-r2.apk. Restricted flag verified. Speech, CPU, app PSS and device RAM capture restarted in captures/stt-20261228-025529-466705.
**VAD19 r2 V09 initial attempt.** Restricted confirmed, tools off. Whisper misheard the Bengaluru request at 100.172 s. CHAT, 0 images, playback completed. Duplicate check unscored.
**VAD19 r2 V09 retry.** Bengaluru transcribed bingalura. PHOTOS returned one preview, one distinct ID, 252 ms. Playback completed at 120.282 s.
**V09 user observation.** One preview, then no more matches reported. No follow-up route logged through 164 s, only silence timeouts after playback. Await device confirmation.
**V09 duplicate-photo test PASS.** Show me more recognized at 190.610 s. PHOTOS in 122 ms, zero new previews, distinct ID count remained one. Playback completed and user confirmed no more matching photos. Tools false. Multiple distinct results still unverified.
**V13 r2 performance.** PSS idle mean 1577.3 MiB, active mean 1789.6 MiB, peak 1822.0 MiB (39 samples). Active CPU 43.1% mean. Device minimum available 1985.5 MiB. Post-end first 22.8 s mean PSS 1797.4 MiB, CPU 4.3%. Different workloads vs VAD19. Report captures/stt-20261228-025529-466705/ram_summary.csv. No UI changes this run.

## VAD20 orb restoration

Restricted Orbit STT reuses LivingOrbScreen and OrbitCallScreen. Tap for one local reply, hold for hands-free conversation. No normal LivingOrbHost action callbacks. Read-only previews retain session deduplication. Test without sending messages or triggering external actions.

**Preflight.** VAD19 installed, USB connected, restricted marker, microphone and photo permissions present.
**VAD20 monitor regression.** 6/6 Python tests passed. Restricted session logging now distinguishes single and hands-free turns.
**VAD20 routing.** Two session tests plus 22 restricted cases plus 64/64 cases passed. 15 ordinary or negative queries avoided media, 8 explicit visual requests retained it, 4 file/audio searches avoided gallery context, plus 37 CSV scenarios.
**VAD20 APK.** Isolated build succeeded in 4m 32s. Nine Kotlin test groups passed.
**VAD20 install.** VAD19 r2 signer matched. Updated in place, SHA-256 matched, version 3.0.0-stt-vad20 and restricted flag verified. Monitor attached PID 25191.
**VAD20 on-device 1.** Leaves question transcribed exactly, hands-free session (single=false) generated local chat in 1274 ms with zero photos, tools off. Playback started. Single tap still needs verification.
**VAD20 V09 2.** User confirmed orb and speech, reported repeated image. The first query was misheard as Engadero with zero images. Exact Bengaluru retry returned one preview, unique=1. Checking subsequent route and whether a prior preview stays visible.
**VAD20 V09 repeat PASS.** Show me more at 130.218 s produced zero previews, unique stayed at one. Playback completed. User confirmed no more matches and previous image cleared. No duplicate retrieval in this session.
**VAD20 V13 hands-free.** Session 39.14–168.22 s, 33 PSS samples. Mean 1653.0 MiB, peak 1686.3 MiB, minimum device available 2257.8 MiB. Mean app CPU 82.7%. Monitor idle cost of orb animation separately.
**VAD20 single tap.** Restricted single=true verified. Rainbow question exact, CHAT generated with tools disabled and zero images. Playback ended at 198.093 s, session ended automatically at 198.500 s. Peak PSS 1698.0 MiB. Updated report to separate between-session idle windows.
**VAD20 closeout.** User confirmed original orb, spoken replies, and one-turn return to idle. Restricted gallery follow-up passed. Post-call mean PSS 1693.9 MiB and CPU 66.2%. High idle CPU warrants V13 profiling. Outgoing actions covered by mock routing only, no external sends. Report captures/stt-20261228-030730-949436/ram_summary.csv.
**VAD21 V13 recovery.** In-place install verified, restricted flag present. User reported successful window capture. Initial ADB failure left no synchronized CPU/RAM or transcript evidence. Restarted both monitors in captures/stt-20261228-032542-849964. CPU samples 65–83% at 36–39 s, PSS 1597.1 MiB at 36.1 s. Session state unconfirmed.
**VAD21 V13/V09 retest.** Start through final playback VAD20 39.14–133.88 s vs VAD21 158.203–215.703 s. Mean app CPU 84.76 → 73.47%, mean PSS 1642.84 → 1665.47 MiB, peak 1686.3 → 1700.9 MiB. Different retry mix and durations. Leaves misheard then exact, Bengaluru one preview then zero on more, tools disabled. Earlier (banging) routed to CHAT, V02 open. No end event by 254 s despite reported hangup. Ignore mislabeled initial idle containing prior session. captures/stt-20261228-032542-849964.
