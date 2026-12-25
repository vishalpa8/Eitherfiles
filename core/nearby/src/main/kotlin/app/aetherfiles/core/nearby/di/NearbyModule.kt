package app.aetherfiles.core.nearby.di

import app.aetherfiles.core.nearby.NativeNearbyEngine
import app.aetherfiles.core.nearby.NearbyEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal abstract class NearbyModule {
    @Binds
    abstract fun bindEngine(engine: NativeNearbyEngine): NearbyEngine
}
