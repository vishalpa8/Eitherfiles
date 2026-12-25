package app.aetherfiles.core.database.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import app.aetherfiles.core.database.AetherDatabase
import app.aetherfiles.core.database.dao.FavoriteDao
import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.database.dao.OperationRecordDao
import app.aetherfiles.core.database.dao.RecentAccessDao
import app.aetherfiles.core.database.dao.SafGrantDao
import app.aetherfiles.core.database.dao.TrashDao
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
    fun provideDatabase(@ApplicationContext context: Context): AetherDatabase =
        Room.databaseBuilder(
            context,
            AetherDatabase::class.java,
            "aether_files.db",
        )
            .addMigrations(AetherDatabase.MIGRATION_1_2, AetherDatabase.MIGRATION_2_3)
            .build()

    @Provides
    fun provideFileIndexDao(db: AetherDatabase): FileIndexDao = db.fileIndexDao()

    @Provides
    fun provideOperationRecordDao(db: AetherDatabase): OperationRecordDao = db.operationRecordDao()

    @Provides
    fun provideTrashDao(db: AetherDatabase): TrashDao = db.trashDao()

    @Provides
    fun provideFavoriteDao(db: AetherDatabase): FavoriteDao = db.favoriteDao()

    @Provides
    fun provideRecentAccessDao(db: AetherDatabase): RecentAccessDao = db.recentAccessDao()

    @Provides
    fun provideSafGrantDao(db: AetherDatabase): SafGrantDao = db.safGrantDao()

    @Provides
    @Singleton
    fun providePreferencesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile("aether_preferences") },
        )
}
