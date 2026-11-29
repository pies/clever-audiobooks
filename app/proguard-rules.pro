# Shrinking for release builds (R8). Libraries with their own rules (Room, Media3, WorkManager,
# OkHttp, Compose) bring them; these cover what doesn't.

# Whisper's JNI functions are found by class and method name.
-keepclasseswithmembernames class pl.ninozaur.audiobooks.library.Whisper { native <methods>; }

# SMB: smbj and the share listing (dcerpc) build some of their messages and packets by
# reflection; kept whole (they're small). BouncyCastle is used directly, so it's shrunk.
-keep class com.hierynomus.** { *; }
-keep class com.rapid7.client.dcerpc.** { *; }
-keep class net.engio.mbassy.** { *; }
-dontwarn com.hierynomus.**
-dontwarn com.rapid7.**
-dontwarn net.engio.mbassy.**
-dontwarn org.bouncycastle.**
-dontwarn javax.el.**
-dontwarn org.slf4j.**

# Crash reports read better with real line numbers.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
