# The app is shipped without code shrinking. Keep these rules for future release builds.
-keepattributes SourceFile,LineNumberTable
-keep class com.cl0udly.deepseekagent.agent.** { *; }
-keep class com.cl0udly.deepseekagent.service.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.jsoup.**
