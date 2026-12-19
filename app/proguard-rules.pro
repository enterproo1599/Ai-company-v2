# AI Company v5 R8 / ProGuard keep rules

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# kotlinx.serialization
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclassmembers class com.example.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room entities, DAOs, and TypeConverters
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class com.example.data.room.entity.** { *; }
-keep class com.example.data.room.dao.** { *; }
-keep class com.example.data.room.RoomConverters { *; }
-dontwarn androidx.room.**

# Koin DI
-keep class org.koin.** { *; }
-dontwarn org.koin.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class okhttp3.** { *; }

# Jsoup / exp4j / Coil / Biometric / Coroutines
-dontwarn org.jsoup.**
-dontwarn net.objecthunter.exp4j.**
-dontwarn coil.**
-dontwarn androidx.biometric.**
-keepclassmembers class kotlinx.coroutines.internal.** { *; }

# Termux BroadcastReceiver
-keep class com.example.domain.engine.TermuxCommandResultReceiver { *; }
-keep class com.example.service.AutomationBootReceiver { *; }

# Keep domain DTOs referenced reflectively
-keep class com.example.domain.models.** { *; }
-keep class com.example.domain.usecases.NlScheduleProposal { *; }
-keep class com.example.data.bridge.** { *; }
-keep class com.example.data.mcp.** { *; }
-keep class com.example.data.hermes.** { *; }
