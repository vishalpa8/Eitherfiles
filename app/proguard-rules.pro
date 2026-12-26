# ML Kit (Google's code scanner) creates its component registrars by reflection. The rule shipped
# with firebase-components keeps the classes but not their constructors, which R8 full mode then
# removes, and the scanner crashes the app the moment it opens.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }

# Keep Room & Hilt generated classes
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**
-keepclassmembers class * {
    @javax.inject.Inject *;
}

# PdfBox-Android, Commons Compress, Zip4j, Zstd-JNI
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-dontwarn com.tom_roush.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.commons.compress.**
-keep class com.github.luben.zstd.** { *; }
-dontwarn com.github.luben.zstd.**
-dontwarn net.lingala.zip4j.**

