# Orbit STT VAD9 handoff

## Resume here

VAD9 (3.0.0-stt-vad9, com.praxis.orbit.stt) is installed alongside ORBIT. Quiet testing ended, monitoring stopped and the temporary flag was removed. The next Orbit STT call needs the spoken phrase **Please learn my voice for this call**. A reference vector stays in memory for that call. Fresh calls require enrollment again. Use only non-private prompts because transcripts may be logged.

Read [the master tracker](VOICE_PRIORITIES.md) and [test guide](SPEECH_TEST.md). Continue V01 with a controlled, consenting second speaker and a background dialogue test in quiet mode. Count false accepts, false rejects and enrollment failures separately. For V02 repeat environmental sounds. For V03 test multiple pauses, soft starts and rapid replies. Measure V06 and V10 again in normal mode because the longer silence window can add latency. Leave V04–V13 on the tracker. Sets B–F I remain pending.

## What changed

* Android Kotlin handles PCM capture, Silero speech detection, Whisper transcription, local WeSpeaker similarity, call UI, intent routing, LiteRT generation, speech playback and timing. Python runs the ADB test harness and scoring. No Python service is required by the microphone module.
* V01 applies to calls in the isolated speech test package. HybridVoiceController selects guarded offline capture. SherpaStreamingVoiceController checks the phrase and passes trimmed audio to CallSpeaker. A 0.45 cosine threshold is experimental. A spoken enrollment phrase can be repeated by anyone. Do not treat a match as authorization to send messages or execute sensitive actions.
* V02 removes sound labels before routing. V03 uses 96 ms blocks. The gate waits 18 quiet blocks for short fragments, 13 for longer uninterrupted speech and 7 after a detected pause and resumption with enough speech. Shared speech and routing code also affects ordinary builds. Review these changes separately before production release.
* OrbitCallController bypasses spoken replies, assistant routing and post-call persistence for the temporary quiet trial. Normal calls can trigger actions. The home orb is a separate input path.
* Earlier changes include contact and transcript correction, token streaming, latency events, model warm-up and lifecycle handling, context selection and the 48-prompt bank. The file manifest covers the cumulative voice work through VAD9.

## Evidence and limits

VAD8 Set A had 4/8 exact first attempts and 25.86% word error rate. Seven visible responses were under two seconds, including an incomplete line. Noise captions and TV speech reached the assistant. VAD9 used a different five-line microphone test. It cannot establish an overall accuracy improvement over Set A.

Two completed VAD9 quiet calls yielded five accepted test lines after enrollment, four exact, one extra word in 32 reference words. Twelve empty or noise results and one low-similarity segment were rejected. Three pre-enrollment attempts were blocked. A later extra call is excluded. No labelled second-speaker control, real action safety or playback latency was tested. All 14 standalone voice tests and five Python monitor tests passed. The full Android suite and a clean Git checkout build remain unverified.

## Rebuild on Windows

Use the existing Orbit Android project, JDK 17, Android SDK 35, Android platform tools and Python 3.10+. Keep the existing app/libs/sherpa-onnx-2.0.4.aar. The tested build used Gradle 8.13. The project wrapper specifies 8.11.1. Run these commands at the project root with Gradle 8.13 available as gradle.

```powershell
./benchmarks/scripts/prepare_voice_model.ps1
gradle "-PorbitSpeechTest=true" :app:assembleDebug
python -m unittest discover -s benchmarks/scripts -p test_orbit_stt.py
gradle "-PorbitSpeechTest=true" :app:testDebugUnitTest --tests "*WhisperSpeechGateTest"
```

The helper verifies the public model checksum. Keep only voice_en.onnx under captures/voice-assets because the entire directory enters the debug APK. Verify the model license before redistributing the binary. Whisper, Silero and Gemma runtime downloads are separate. The test phone already had them.

Confirm app/build/outputs/apk/debug/output-metadata.json identifies com.praxis.orbit.stt before installing. Use adb install -r app/build/outputs/apk/debug/app-debug.apk only with the same signing key. Keep the original debug keystore private. If Android reports a signing mismatch, stop and recover the original key. Uninstalling erases application data.

## Quiet microphone test

Open Orbit STT. With one authorized phone connected, enable the marker before starting a call.

```powershell
adb shell run-as com.praxis.orbit.stt touch files/quiet_voice_test
python benchmarks/scripts/orbit_stt.py --test-copy --watch 300
```

Long-press the orb, say the reference phrase, wait for Voice ready and read one line at a time. End the call. Remove the marker even if a test fails.

```powershell
adb shell run-as com.praxis.orbit.stt rm -f files/quiet_voice_test
```

Check VOICE_TEST_START, VOICE_GATE, WHISPER_VAD, WHISPER_FINAL and VOICE_TEST_END. The monitor follows one process. Reconnect after any restart. Keep captures, model files, APKs, signing keys, personal transcripts and device logs out of source control. Local report links in the tracker point to private artifacts and will not resolve on a clean checkout.
