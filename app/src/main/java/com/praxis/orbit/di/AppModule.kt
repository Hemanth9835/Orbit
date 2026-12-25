package com.praxis.orbit.di

import android.content.Context
import com.praxis.orbit.BuildConfig
import com.praxis.orbit.benchmark.BenchmarkCandidates
import com.praxis.orbit.data.TaskRepository
import com.praxis.orbit.execution.ExternalCalendarConflictReader
import com.praxis.orbit.input.TextInputManager
import com.praxis.orbit.input.VoiceInputController
import com.praxis.orbit.intelligence.MockSLMEngine
import com.praxis.orbit.intelligence.SLMEngine
import com.praxis.orbit.modelmanager.AndroidNetworkMonitor
import com.praxis.orbit.modelmanager.DataStoreModelMetadataStore
import com.praxis.orbit.modelmanager.ModelDownloader
import com.praxis.orbit.modelmanager.ModelManager
import com.praxis.orbit.modelmanager.ModelStorage
import com.praxis.orbit.modelmanager.ModelVerifier
import com.praxis.orbit.orchestrator.ActionOrchestrator
import com.praxis.orbit.permissions.PermissionManager
import com.praxis.orbit.personalization.UserPreferencesStore
import com.praxis.orbit.voice.TextToSpeechController
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MockEngine

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideModelStorage(@ApplicationContext context: Context): ModelStorage =
        ModelStorage(File(context.filesDir, "models"))

    @Provides
    @Singleton
    fun provideModelManager(
        @ApplicationContext context: Context,
        storage: ModelStorage,
        preferencesStore: UserPreferencesStore
    ): ModelManager = ModelManager(
        storage = storage,
        downloader = ModelDownloader(),
        verifier = ModelVerifier(),
        networkMonitor = AndroidNetworkMonitor(context),
        metadataStore = DataStoreModelMetadataStore(context),
        appVersion = BuildConfig.VERSION_NAME,
        strictOfflineProvider = { preferencesStore.preferencesFlow.first().strictOfflineMode }
    ).apply {
        setCandidateManifest(BenchmarkCandidates.primaryCandidate.manifest)
    }

    @Provides
    @Singleton
    @MockEngine
    fun provideMockSlmEngine(): SLMEngine = MockSLMEngine()

    @Provides
    @Singleton
    fun provideTextInputManager(): TextInputManager = TextInputManager()

    @Provides
    fun provideVoiceInputController(@ApplicationContext context: Context): VoiceInputController =
        com.praxis.orbit.input.HybridVoiceController(
            context = context,
            strictOfflineProvider = { UserPreferencesStore.cachedStrictOffline }
        )

    @Provides
    @Singleton
    fun provideActionOrchestrator(
        @ApplicationContext context: Context,
        taskRepository: TaskRepository
    ): ActionOrchestrator = ActionOrchestrator(
        repository = taskRepository,
        externalConflictChecker = { date, startTime, durationMinutes ->
            ExternalCalendarConflictReader.findOverlappingEvents(
                context = context,
                date = date,
                startTime = startTime,
                durationMinutes = durationMinutes
            )
        }
    )

    @Provides
    @Singleton
    fun provideUserPreferencesStore(@ApplicationContext context: Context): UserPreferencesStore =
        UserPreferencesStore(context)

    @Provides
    fun provideTextToSpeechController(@ApplicationContext context: Context): TextToSpeechController =
        TextToSpeechController(context)

    @Provides
    @Singleton
    fun providePermissionManager(@ApplicationContext context: Context): PermissionManager =
        PermissionManager(context)
}
