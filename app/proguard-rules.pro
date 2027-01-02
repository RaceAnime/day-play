# Day Play — Release shrinking rules
# Day Play is an extension host (.ewasm, .eapk, .arch, JS plugins, .apk/.jar).
# External bytecode links against host APIs by name, so never obfuscate names.
-dontobfuscate

# Keep full Kotlin & host library runtime APIs called dynamically by .eapk extensions via DexClassLoader
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class com.google.gson.** { *; }
-keep class org.jsoup.** { *; }
-keep class io.ktor.** { *; }
-keep interface io.ktor.** { *; }
-keep class dev.brahmkshatriya.echo.** { *; }
-keep interface dev.brahmkshatriya.echo.** { *; }

# Keep Echo NanoWasm Android driver contract
-keep public interface dev.brahmkshatriya.echo.host.EchoAndroid* {
    public <methods>;
}
-keep public class dev.brahmkshatriya.echo.host.EchoAndroidDriver$DefaultImpls {
    public <methods>;
}
-keep public class dev.brahmkshatriya.echo.host.EchoAndroidDriverContext {
    public <methods>;
    public <fields>;
}

# Keep NanoWasm JNI callbacks invoked by native C runtime
-keep class dev.brahmkshatriya.nanowasm.internal.JniHostImportsBridge {
    long[] invoke(int, long, long[]);
    java.lang.String consumeError();
}
-keep class dev.brahmkshatriya.nanowasm.internal.JniHttpHandlerBridge {
    dev.brahmkshatriya.nanowasm.internal.JniHttpOperation start(byte[], byte[]);
    void close();
}
-keep class dev.brahmkshatriya.nanowasm.internal.JniHttpOperation {
    int pollStatus();
    dev.brahmkshatriya.nanowasm.internal.JniHttpResponse takeResponse();
    void cancel();
}
-keep class dev.brahmkshatriya.nanowasm.internal.JniHttpResponse {
    byte[] getMetadata();
    byte[] getBody();
}

# Keep QuickJS JNI bindings for .arch & JS plugins
-keep class com.dokar.quickjs.** { *; }
-keep class io.github.dokar3.quickjs.** { *; }

# Keep Day Play core models & kotlinx.serialization serializers
-keep class com.raceanime.dayplay.core.** { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keepclassmembers class * {
    @kotlinx.serialization.Serializable *;
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep NewPipeExtractor & Rhino JS engine for YouTube signature/n-param deciphering
-keep class org.schabi.newpipe.** { *; }
-keep class org.mozilla.** { *; }
-keep class com.grack.nanojson.** { *; }
-dontwarn org.mozilla.**
-dontwarn org.schabi.newpipe.**
-dontwarn com.grack.nanojson.**

# Keep OkHttp / Ktor / Media3 / Protobuf runtime reflection paths
-keep class com.google.protobuf.** { *; }
-dontwarn java.lang.management.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn kotlin.annotations.jvm.**
-dontwarn com.google.gson.**
-dontwarn dev.brahmkshatriya.echo.**
-dontwarn dev.brahmkshatriya.nanowasm.**
-dontwarn org.slf4j.**
