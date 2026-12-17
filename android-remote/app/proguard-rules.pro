-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# App classes (models, serialization, UI entrypoints)
-keep class com.hamrochurch.remote.AradhanaRemoteApp { *; }
-keep class com.hamrochurch.remote.model.** { *; }
-keep class com.hamrochurch.remote.data.** { *; }
-keep class com.hamrochurch.remote.network.** { *; }
-keep class com.hamrochurch.remote.security.** { *; }

# Socket.IO / Engine.IO reflection
-keep class io.socket.** { *; }
-dontwarn io.socket.**
-dontwarn org.json.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# AndroidX Security Crypto / Tink
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# CameraX / ML Kit Barcode / ZXing
-keep class androidx.camera.** { *; }
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
-dontwarn com.google.zxing.**
