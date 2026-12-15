package app.ironlog.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import app.ironlog.data.ai.AiClient
import app.ironlog.data.ai.AnthropicAiClient
import app.ironlog.data.ai.AnthropicPhotoClient
import app.ironlog.data.ai.ApiKeyStore
import app.ironlog.data.ai.KeystoreApiKeyStore
import app.ironlog.data.ai.PhotoAiClient
import app.ironlog.data.backup.AutoBackupScheduler
import app.ironlog.data.health.HealthConnectGateway
import app.ironlog.data.health.HealthConnectSteps
import app.ironlog.data.health.HealthGateway
import app.ironlog.data.health.StepsGateway
import app.ironlog.data.repo.SystemTimeSource
import app.ironlog.data.repo.TimeSource
import app.ironlog.service.DataChanges

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
    @Binds
    abstract fun timeSource(impl: SystemTimeSource): TimeSource

    @Binds
    abstract fun dataChanges(impl: DataChanges): AutoBackupScheduler

    @Binds
    abstract fun healthGateway(impl: HealthConnectGateway): HealthGateway

    @Binds
    abstract fun stepsGateway(impl: HealthConnectSteps): StepsGateway

    @Binds
    abstract fun apiKeyStore(impl: KeystoreApiKeyStore): ApiKeyStore

    @Binds
    abstract fun aiClient(impl: AnthropicAiClient): AiClient

    @Binds
    abstract fun photoAiClient(impl: AnthropicPhotoClient): PhotoAiClient
}
