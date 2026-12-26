# Keep Android components referenced in AndroidManifest.xml and XML resources
-keep class com.sahl.voice.MainActivity { *; }
-keep class com.sahl.voice.SahlVoiceImeService { *; }
-keep class com.sahl.voice.ApkFileProvider { *; }
-keep class com.sahl.voice.BuildConfig { *; }
-keep class org.json.** { *; }
-dontwarn java.nio.file.**
