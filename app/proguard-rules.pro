# TDLib native JNI bindings (required so JNI lookups never break under R8)
-keep class org.drinkless.tdlib.** { *; }
-keepclassmembers class org.drinkless.tdlib.** { *; }
-dontwarn org.drinkless.tdlib.**

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclassmembers class com.example.domain.model.** {
    *** Companion;
    public static final ** INSTANCE;
}
-keep @kotlinx.serialization.Serializable class com.example.** { *; }

# Room entities and DAOs
-keep class com.example.data.db.** { *; }
-dontwarn androidx.room.**

# Hilt / Dagger entry points
-keep class com.example.HandBotApplication { *; }
-keep class com.example.ui.MainActivity { *; }
-keep class com.example.service.** { *; }
-dontwarn dagger.hilt.**
