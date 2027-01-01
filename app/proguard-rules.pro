# sherpa-onnx reads its configuration via JNI from the field names.
-keep class com.k2fsa.sherpa.onnx.** { *; }
# Only for formats we do not unpack.
-dontwarn org.apache.commons.compress.**
# Crash reports a user attaches to an issue must be readable; the code is public anyway.
-keepnames class io.github.norobb.longcut.** { *; }
# Shizuku builds it by name in a process of its own.
-keep class io.github.norobb.longcut.InstallService { <init>(); }
