# Keep Room & Hilt generated classes
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**
-keepclassmembers class * {
    @javax.inject.Inject *;
}
