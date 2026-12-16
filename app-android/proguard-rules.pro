# R8 rules of the Android app, on top of proguard-android-optimize.txt and the rules the libraries ship themselves.
# Only what is reached by name at run time is kept here; everything else is shrunk, optimized and renamed.
# Covered without a rule here: classes named in AndroidManifest.xml (aapt2 writes their rules), kotlinx.serialization,
# OkHttp, Compose, CameraX, kotlinx.coroutines and androidx (each ships its own rules), and BouncyCastle's ML-KEM,
# which is called directly with no provider and no reflection.

# JNA: its native part (libjnidispatch) looks up JNA's own classes, fields and methods by name; JNA asks for all of it.
-keep class com.sun.jna.** { *; }
# JNA structures: their fields are read by name in the order getFieldOrder gives, and they are made by reflection.
-keepclassmembers class * extends com.sun.jna.Structure { <fields>; <init>(...); }
# lazysodium: Native.register binds every native method of this class to the libsodium symbol of the same name.
-keep class com.goterl.lazysodium.Sodium { native <methods>; }
# lazysodium: this class is registered with Native.register too, so it keeps its own name and is never merged.
-keep class com.goterl.lazysodium.SodiumAndroid
# JNA: its AWT helpers (window and component ids) name desktop classes Android does not have; that road never runs here.
-dontwarn java.awt.Component
# JNA: the same AWT helpers.
-dontwarn java.awt.GraphicsEnvironment
# JNA: the same AWT helpers.
-dontwarn java.awt.HeadlessException
# JNA: the same AWT helpers.
-dontwarn java.awt.Window
# The request client tells a connection that never left by the simple class name of this failure (KtorWireClient).
-keepnames class io.ktor.client.network.sockets.ConnectTimeoutException
