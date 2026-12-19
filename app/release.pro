# Remove unused code (including Bouncy Castle EST helpers). Preserve names for APK inspection.
-dontobfuscate
-dontoptimize
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
