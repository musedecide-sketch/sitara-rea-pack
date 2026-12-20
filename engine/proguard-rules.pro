# Shrink on, obfuscate OFF: class/method names must stay stable for
# DexClassLoader entry point, ServiceLoader plugins and reflection.
-dontobfuscate
-keepattributes Signature,Exceptions,InnerClasses,EnclosingMethod,*Annotation*

# Pack entry point loaded by name from the host app.
-keep class com.sitara.rea.EngineImpl { public <init>(); public *; }

# jadx plugins are discovered via META-INF/services (ServiceLoader).
-keep class jadx.** { *; }
-keep class org.slf4j.** { *; }

# apktool is called reflectively (Config/ApkDecoder API differs across
# versions); keep the whole brut tree so decode paths survive shrinking.
-keep class brut.** { *; }

# baksmali / dexlib2 (Google smali) — keep public API surface.
-keep class com.android.tools.smali.** { *; }

# Optional/desktop-only references that must not fail the build:
# antlr (smali assembly, excluded), aapt2 desktop binaries (stripped),
# junit, slf4j binding, java.desktop bits jadx/apktool reference.
-dontwarn org.antlr.**
-dontwarn org.junit.**
-dontwarn junit.**
-dontwarn org.slf4j.impl.**
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn sun.**
-dontwarn com.sun.**
-dontwarn org.jf.**

-dontwarn javax.imageio.**
-dontwarn org.jetbrains.annotations.**
-dontwarn com.android.tools.smali.smali.**
