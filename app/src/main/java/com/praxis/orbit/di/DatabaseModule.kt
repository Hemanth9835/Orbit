package com.praxis.orbit.di

import android.content.Context
import com.praxis.orbit.data.RoomTaskRepository
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.TaskRepository
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.repository.BrainRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideTaskDatabase(@ApplicationContext context: Context): TaskDatabase =
        TaskDatabase.getInstance(context)

    @Provides
    fun provideBrainDao(database: TaskDatabase): BrainDao = database.brainDao()

    @Provides
    @Singleton
    fun provideBrainRepository(brainDao: BrainDao): BrainRepository = BrainRepository(brainDao)

    @Provides
    @Singleton
    fun provideTaskRepository(brainDao: BrainDao): TaskRepository = RoomTaskRepository(brainDao)
}
