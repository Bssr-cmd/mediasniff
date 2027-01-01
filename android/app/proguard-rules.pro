-keep class com.yausername.** { *; }
-dontwarn com.yausername.**
-keep class org.apache.commons.** { *; }
-dontwarn org.apache.commons.**
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**

-keep class net.mediasniff.android.core.** { *; }
-keep class net.mediasniff.android.data.** { *; }
-keep class net.mediasniff.android.sniffer.MediaSniffBridge { *; }
-keep class net.mediasniff.android.engine.YtJsSandbox$JsBridge { *; }

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
