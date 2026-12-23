# ==============================================================================
# ORBIT Release R8 / ProGuard Rules
# Protects JNI bridges (LiteRT-LM, LiteRT, Sherpa-ONNX, SQLCipher), Room,
# WorkManager, Hilt, ML Kit, Tool reflection, and strips debug logs in release.
# ==============================================================================

# --- Preserve Annotations & Kotlin Metadata for LiteRT-LM @Tool / @ToolParam Reflection ---
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault
-keep class kotlin.Metadata { *; }

# --- LiteRT & LiteRT-LM (Gemma 4 GPU Engine + Tool Calling) ---
-keep class com.google.ai.edge.litertlm.** { *; }
-keepclassmembers class com.google.ai.edge.litertlm.** {
    native <methods>;
    <fields>;
    <methods>;
}
-keep class com.google.ai.edge.litert.** { *; }
-keepclassmembers class com.google.ai.edge.litert.** {
    native <methods>;
    <fields>;
    <methods>;
}
-keep @com.google.ai.edge.litertlm.Tool class * { *; }
-keepclassmembers class * {
    @com.google.ai.edge.litertlm.Tool <methods>;
}
-keep class com.praxis.orbit.intelligence.OrbitDeviceToolSet {
    *;
}
-dontwarn com.google.ai.edge.litertlm.**
-dontwarn com.google.ai.edge.litert.**

# --- Sherpa-ONNX JNI Bridge (Silero VAD, Whisper ASR, Neural VITS TTS) ---
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclassmembers class com.k2fsa.sherpa.onnx.** {
    native <methods>;
    <fields>;
    <methods>;
}
-dontwarn com.k2fsa.sherpa.onnx.**

# --- SQLCipher Android JNI Bridge (net.zetetic:sqlcipher-android) ---
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.sqlcipher.** { *; }
-keepclassmembers class net.zetetic.database.sqlcipher.** {
    native <methods>;
}

# --- Room Database, DAOs, and Entities ---
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-dontwarn androidx.room.paging.**

# --- WorkManager Workers, Receivers & Services ---
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.praxis.orbit.ingestion.PassiveIngestionWorker { *; }
-keep class com.praxis.orbit.ingestion.OrbitNotificationListenerService { *; }
-keep class com.praxis.orbit.modelmanager.ModelDownloadWorker { *; }
-keep class com.praxis.orbit.productivity.ProactiveBriefingWorker { *; }
-keep class com.praxis.orbit.productivity.TaskReminderWorker { *; }
-keep class com.praxis.orbit.companion.CounterfactualNightWorker { *; }
-keep class com.praxis.orbit.call.OrbitIncomingCallReceiver { *; }
-keep class com.praxis.orbit.call.OrbitBootReceiver { *; }

# --- Hilt / Dagger ---
-keep class dagger.hilt.** { *; }
-keep @dagger.hilt.android.AndroidEntryPoint class * { *; }
-keep @dagger.hilt.android.lifecycle.HiltViewModel class * { *; }

# --- ML Kit On-Device Vision / OCR ---
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# --- OkHttp & Okio ---
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# --- Strip debug/verbose/info Logcat calls in release builds (Zero PII Leaks) ---
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
