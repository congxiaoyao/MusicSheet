# Kotlin Serialization(官方插件已生成大部分规则,这里补 R8 需要的)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# 保留序列化数据模型类
-keep class com.musicsheet.tv.core.model.** { *; }
-keep class com.musicsheet.tv.core.theory.** { *; }
-keep class com.musicsheet.tv.core.serialize.** { *; }

# Compose
-dontwarn androidx.compose.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# DataStore
-keep class androidx.datastore.** { *; }

# R 文件
-keep class **.R { *; }
-keep class **.R$* { *; }
