# Keep kotlinx.serialization classes if release shrinking is enabled later.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class com.wefriendcheck.app.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
