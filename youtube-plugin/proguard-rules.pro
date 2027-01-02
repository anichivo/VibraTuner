# yt-dlp models and the updater use Jackson at runtime.
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
-keep class com.yausername.youtubedl_common.** { *; }
-keep class com.fasterxml.jackson.annotation.** { *; }
-keep class com.fasterxml.jackson.databind.** { *; }

# ExtraFieldUtils registers ZIP metadata handlers through Class.newInstance().
-keep class * implements org.apache.commons.compress.archivers.zip.ZipExtraField {
    public <init>();
}

# Optional JavaBeans and DOM support is absent on Android.
-dontwarn java.beans.ConstructorProperties
-dontwarn java.beans.Transient
-dontwarn org.w3c.dom.bootstrap.DOMImplementationRegistry
