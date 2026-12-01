# Vosk JNI & Model bindings
-keep class org.vosk.** { *; }
-dontwarn org.vosk.**

# Google ML Kit Translate
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# Room Database
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# App Model Classes
-keep class com.hellotalk.livecaption.data.** { *; }
