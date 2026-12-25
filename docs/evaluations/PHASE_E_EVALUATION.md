# Phase E Evaluation — True Offline Voice Conversation Loop

## Scope
Phase E: Barge-in TTS interruption, Hinglish/Indian-English voice transcript normalization, and single-lifecycle `TextToSpeechController`.

## Implemented Artifacts
- `VoiceTranscriptNormalizer.kt`: Normalizes spoken `"rupees X"` -> `"₹X"`, `"aaj"` -> `"today"`, `"kal"` -> `"tomorrow"`.
- `OrbitViewModel.kt`: Calls `ttsController?.stop()` on `startVoiceCapture()` (barge-in) and normalizes `FinalTranscript`.
- `PhaseEVoiceTest.kt`: Unit test verifying Hinglish & spoken currency normalization.
