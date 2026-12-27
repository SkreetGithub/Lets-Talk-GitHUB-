# WebRTC: its C++ code looks Java classes up by name.
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
-dontwarn org.webrtc.**
-dontwarn org.jni_zero.**
# Readable crash reports in Play Console (mapping.txt is kept by CI).
-keepattributes SourceFile,LineNumberTable
