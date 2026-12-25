package app.aetherfiles.core.operations.di

import app.aetherfiles.core.operations.AndroidTransferNotificationSink
import app.aetherfiles.core.operations.AndroidTrashRootProvider
import app.aetherfiles.core.operations.OperationJournalStore
import app.aetherfiles.core.operations.ProviderLookup
import app.aetherfiles.core.operations.RegistryProviderLookup
import app.aetherfiles.core.operations.RoomOperationJournalStore
import app.aetherfiles.core.operations.RoomTrashStore
import app.aetherfiles.core.operations.TransferNotificationSink
import app.aetherfiles.core.operations.TrashRootProvider
import app.aetherfiles.core.operations.TrashStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class OperationsModule {
    @Binds
    @Singleton
    abstract fun bindProviderLookup(impl: RegistryProviderLookup): ProviderLookup

    @Binds
    @Singleton
    abstract fun bindOperationJournalStore(impl: RoomOperationJournalStore): OperationJournalStore

    @Binds
    @Singleton
    abstract fun bindTrashStore(impl: RoomTrashStore): TrashStore

    @Binds
    @Singleton
    abstract fun bindTrashRootProvider(impl: AndroidTrashRootProvider): TrashRootProvider

    @Binds
    @Singleton
    abstract fun bindTransferNotificationSink(impl: AndroidTransferNotificationSink): TransferNotificationSink
}
