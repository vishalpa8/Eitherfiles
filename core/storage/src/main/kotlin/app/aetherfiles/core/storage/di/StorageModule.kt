package app.aetherfiles.core.storage.di

import app.aetherfiles.core.storage.local.AndroidLocalRootDiscoverer
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class StorageModule {
    @Binds
    @Singleton
    abstract fun bindLocalRootDiscoverer(impl: AndroidLocalRootDiscoverer): LocalRootDiscoverer
}
