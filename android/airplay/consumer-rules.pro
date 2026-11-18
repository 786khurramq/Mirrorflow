# JNI entry points and callbacks are looked up by name from native code.
-keep class io.github.jqssun.airplay.bridge.** { *; }
-keepclassmembers class * implements io.github.jqssun.airplay.bridge.RaopCallbackHandler { *; }
-keepclassmembers class * implements io.github.jqssun.airplay.bridge.LogListener { *; }
