# ORBIT Known Issues & Remaining Roadmap

> **Last Updated:** 2026-12-11 (`v2.0.0`, Post-Redesign Phases 0–4)

## Resolved Critical Issues (Phases 0–4)
- **Fixed:** `ON CONFLICT REPLACE` + `ON DELETE CASCADE` silently wiping `person_interactions` and `conversation_messages`.
- **Fixed:** Inverted `FLAG_SECURE` clearing screen-capture protection when unlocked.
- **Fixed:** Release Logcat PII leaks in `OrbitViewModel.trace()`.
- **Fixed:** SQLCipher `user_version` reset during plaintext-to-encrypted DB migration & missing FTS4 sync triggers on `MIGRATION_2_3` / `MIGRATION_5_6`.
- **Fixed:** API 26–28 `NoSuchMethodError` in `UsageRoutineCollector`.
- **Fixed:** Native `llama.cpp` `release()` SIGSEGV race & double-model benchmark OOM.
- **Fixed:** `NetworkEgressFirewall` HTTP 302 redirect bypass & placebo `strictOfflineMode` toggle.
- **Fixed:** Self-poisoning `AutoMemoryExtractor` loop, greedy `AgentToolRouter` hijacks, and Faithfulness Gate blocking general world Q&A.
- **Fixed:** Real user failure captures (`Error 1–5`, `Log 1–2`) including ordinal dates, `"6 in the evening"`, missing inline chat Confirm/Edit buttons, future-dated alarms, 10× receipt comma truncation, and paid-bill accounting black hole.
- **Fixed:** Unrecoverable Keystore-encrypted backups (replaced with user-passphrase `ORBIT_BACKUP_V2` full-vault export & restore) and stranded unencrypted camera JPEGs.
- **Fixed:** Empty `proguard-rules.pro` for minified R8 release builds.

## Remaining Backlog (Post-v2.0.0)
1. **Google Play Store Permissions Review:** `AndroidManifest.xml` still declares `READ_SMS` and `READ_CALL_LOG` for sideloaded builds; replace with an opt-in `NotificationListenerService` before Google Play Store submission.
2. **Compose Monolith Decomposition:** `HomeScreen.kt` still contains multiple tab composables in one file; continue splitting into feature-sliced UDF screens (`feature/ask`, `feature/lifegraph`, `feature/today`, `feature/vault`) backed by dedicated `@HiltViewModel`s.
3. **True GBNF Grammar Support in JNI Wrapper:** `dev.ffmpegkit-maintained:llama-android:0.1.1` currently exposes `Llama.complete(model, prompt, systemPrompt, maxTokens)` without a GBNF grammar argument; upgrade or fork the JNI binding to pass native `llama_sampler_init_grammar` when available.
4. **Instrumented 4 GB Device Soak Tests:** Run physical 4 GB Android device tests covering Room v1→v7 migration, process death during Camera capture, and long-session memory profiles.
