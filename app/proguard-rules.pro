# SPDX-License-Identifier: GPL-3.0-or-later
#
# Keeps for the Rust core's Kotlin bindings (from NectarLink's
# android/app/proguard-rules.pro, GPL-3.0-or-later): the UniFFI-generated
# package and JNA are called by name from native code.

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

-keep class com.sun.jna.** { *; }
-keep interface com.sun.jna.** { *; }
-keep class * extends com.sun.jna.Structure {
    public <init>(...);
    <fields>;
    <methods>;
}
-keep class * implements com.sun.jna.Structure$ByValue { *; }
-keep class * implements com.sun.jna.Structure$ByReference { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keep class * implements com.sun.jna.Library { *; }
-keepclassmembers class java.nio.Buffer {
    long address;
    int capacity;
}
-dontwarn com.sun.jna.**
-dontwarn java.awt.**

-keep class uniffi.** { *; }
-keep interface uniffi.** { *; }
-keep class app.nectarlink.core.** { *; }
-keep interface app.nectarlink.core.** { *; }

# Compose previews and the like aren't shipped; nothing else to keep.
