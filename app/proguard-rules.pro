# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class com.shieldhero.app.data.backup.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.shieldhero.app.data.backup.**$$serializer { *; }

# Tink (security-crypto) references compile-time-only annotations.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn javax.annotation.concurrent.**

# Room-generated database implementation is created reflectively.
-keep class * extends androidx.room.RoomDatabase { <init>(); }

# WorkManager instantiates workers by class name.
-keep class * extends androidx.work.ListenableWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }
