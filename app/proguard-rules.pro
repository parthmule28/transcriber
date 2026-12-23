# Keep Room database classes and generated implementations referenced by reflection.
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keep class com.parthmule.transcriber.storage.TranscriptDatabase_Impl { *; }

# Preserve readable stack trace line numbers and source file names in release crashes.
-keepattributes SourceFile,LineNumberTable
