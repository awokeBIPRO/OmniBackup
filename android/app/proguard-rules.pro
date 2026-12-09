# Keep Kotlinx Serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.omnibackup.app.data.api.**$$serializer { *; }
-keepclassmembers class com.omnibackup.app.data.api.** {
    *** Companion;
}
-keepclasseswithmembers class com.omnibackup.app.data.api.** {
    kotlinx.serialization.KSerializer serializer(...);
}
