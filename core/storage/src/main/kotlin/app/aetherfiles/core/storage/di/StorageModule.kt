package app.aetherfiles.core.storage.di

import app.aetherfiles.core.storage.local.AndroidLocalRootDiscoverer
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import app.aetherfiles.core.storage.mediastore.AndroidMediaScanRequester
import app.aetherfiles.core.storage.mediastore.MediaScanRequester
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class StorageModule {
    @Binds
    abstract fun bindLocalRootDiscoverer(impl: AndroidLocalRootDiscoverer): LocalRootDiscoverer

    @Binds
    abstract fun bindMediaScanRequester(impl: AndroidMediaScanRequester): MediaScanRequester
}
