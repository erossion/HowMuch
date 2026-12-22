package com.howmuch.app.di

import android.content.Context
import androidx.room.Room
import com.howmuch.app.data.local.HowMuchDatabase
import com.howmuch.app.data.repository.RoomAccountingStore
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.interfaces.ConfigurableGracePeriodPolicy
import com.howmuch.app.domain.interfaces.LockGracePeriodPolicy
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseAndNetworkModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): HowMuchDatabase =
        Room.databaseBuilder(
            context,
            HowMuchDatabase::class.java,
            "howmuch.db"
        )
            .addMigrations(com.howmuch.app.data.local.ledgerMigration, com.howmuch.app.data.local.historyMigration, com.howmuch.app.data.local.reviewMigration, com.howmuch.app.data.local.fundingMigration, com.howmuch.app.data.local.protectedMigration(context), com.howmuch.app.data.local.seriesMigration(context))
            .addCallback(com.howmuch.app.data.local.timelineCallback)
            .build()

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideGracePeriodPolicy(): LockGracePeriodPolicy = ConfigurableGracePeriodPolicy()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class StoreBindingModule {
    @Binds
    @Singleton
    abstract fun bindAccountingStore(impl: RoomAccountingStore): AccountingStore
}
