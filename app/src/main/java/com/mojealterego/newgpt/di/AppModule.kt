package com.mojealterego.newgpt.di

import java.net.Proxy
import android.content.Context
import androidx.room.Room
import com.mojealterego.newgpt.data.local.AgentStore
import com.mojealterego.newgpt.data.local.ChatDatabase
import com.mojealterego.newgpt.data.local.MessageDao
import com.mojealterego.newgpt.data.local.RoomWorkloadIdempotencyLedger
import com.mojealterego.newgpt.data.local.RoomWorkloadOutbox
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadOutbox
import com.mojealterego.newgpt.data.local.SecureSettings
import com.mojealterego.newgpt.data.repository.ChatRepositoryImpl
import com.mojealterego.newgpt.data.remote.SystemPublicAddressResolver
import com.mojealterego.newgpt.data.remote.PublicOnlyOkHttpDns
import com.mojealterego.newgpt.domain.cognitive.PublicAddressResolver
import com.mojealterego.newgpt.domain.agent.AgentRepository
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadIdempotencyLedger
import com.mojealterego.newgpt.domain.repository.ChatRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton
    fun providePublicAddressResolver(implementation: SystemPublicAddressResolver): PublicAddressResolver =
        implementation

    @Provides @Singleton
    fun provideHttpClient(publicDns: PublicOnlyOkHttpDns): HttpClient = HttpClient(OkHttp) {
        followRedirects = false
        engine {
            config {
                followRedirects(false)
                followSslRedirects(false)
                proxy(Proxy.NO_PROXY)
                dns(publicDns)
            }
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 15_000
        }
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; isLenient = true }) }
    }

    @Provides @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ChatDatabase =
        Room.databaseBuilder(context, ChatDatabase::class.java, "newgpt.db")
            .addMigrations(ChatDatabase.MIGRATION_1_2, ChatDatabase.MIGRATION_2_3, ChatDatabase.MIGRATION_3_4, ChatDatabase.MIGRATION_4_5, ChatDatabase.MIGRATION_5_6)
            .build()

    @Provides fun provideDao(db: ChatDatabase): MessageDao = db.messageDao()

    @Provides @Singleton
    fun provideWorkloadIdempotencyLedger(
        implementation: RoomWorkloadIdempotencyLedger
    ): WorkloadIdempotencyLedger = implementation

    @Provides @Singleton
    fun provideWorkloadOutbox(implementation: RoomWorkloadOutbox): WorkloadOutbox =
        implementation

    @Provides @Singleton
    fun provideRepository(impl: ChatRepositoryImpl): ChatRepository = impl

    @Provides @Singleton
    fun provideAgentRepository(store: AgentStore): AgentRepository = store
}
