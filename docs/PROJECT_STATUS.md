# ORBIT Project Status

- **Current Version:** `2.0.0` (`versionCode = 2`)
- **Database Schema:** Encrypted SQLCipher Room `v7` (includes LifeGraph v2 `lg_nodes`, `lg_nodes_fts`, `lg_edges`, `lg_embeddings`, `lg_events`)
- **DI & Runtime:** Hilt `2.52` (KSP), Debug `StrictMode`, `OnDeviceSLMEngine` dedicated native executor, `ModelDownloadWorker`, pre-DNS/redirect `NetworkEgressInterceptor`

## Completed Redesign Phases
| Phase | Focus | Status |
|---|---|---|
| **Phase 0** | Stop the Bleed & Purge Dead Code (CASCADE fix, `FLAG_SECURE`, Logcat guard, SQLCipher `user_version`, API 26 fix, Hilt DI, `StrictMode`, ProGuard) | **Complete** |
| **Phase 1** | Hardened SLM Runtime (`TokenBudgeter`, memory trim), OkHttp `NetworkEgressInterceptor`, `ModelDownloadWorker`, LifeGraph v2 schema (DB v7), Passphrase Backup/Restore | **Complete** |
| **Phase 2** | Cognitive Core (`ChronosTemporalParser`, `DialogueFrameManager`), `MemoryWriteGate`, `LocalSemanticEmbedder` (384-dim INT8), 4-Channel `LifeGraphRetriever`, Router/Finance/OCR/SMS fixes | **Complete** |
| **Phase 3** | Unified Safe Action Engine (`PolicyEngine` v2, enforced `WorkflowStateMachine`), Inline Chat Confirm/Edit Cards, Future-Dated `AlarmAdapter`, Writable UTC `CalendarAdapter`, Doze-Aware Reminders, Widget `onNewIntent`, Voice/TTS fixes | **Complete** |
| **Phase 4** | 4 GB OCR/RAM hardening, temp JPEG cleanup, full vault wipe, 50-case `OrbitGoldenEvalTest`, R8 release APK verification (`assembleRelease`), Documentation sync | **Complete** |
