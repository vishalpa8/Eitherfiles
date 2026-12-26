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

# PdfBox-Android, BouncyCastle, Commons Compress, Zip4j, Zstd-JNI
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-dontwarn com.tom_roush.**
# BouncyCastle providers, digests, and ciphers are instantiated dynamically by PdfBox when
# opening or saving password-protected PDFs; stripping them breaks encrypted PDFs in release builds.
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.crypto.** { *; }
-keep class org.bouncycastle.asn1.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.apache.commons.compress.**
-keep class com.github.luben.zstd.** { *; }
-dontwarn com.github.luben.zstd.**
-dontwarn net.lingala.zip4j.**
# Archive formats only run when a user opens that kind of file, so a class R8 stripped or renamed
# would surface as a crash on one format long after release. Kept whole rather than guessed at.
-keep class org.apache.commons.compress.** { *; }
-keep class org.tukaani.xz.** { *; }
-dontwarn org.tukaani.xz.**
-keep class net.lingala.zip4j.** { *; }

# Nearby Rust JNI bridge: method names and signatures are resolved natively by libaether_nearby.so.
-keep class app.aetherfiles.core.nearby.NearbyNative { *; }

