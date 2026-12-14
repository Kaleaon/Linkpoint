-keepattributes *Annotation*, InnerClasses
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class app.linkpoint.core.**$$serializer { *; }
-keepclassmembers class app.linkpoint.core.** { *** Companion; }
-keepclasseswithmembers class app.linkpoint.core.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class app.linkpoint.viewer.**$$serializer { *; }
-keepclassmembers class app.linkpoint.viewer.** { *** Companion; }
-keepclasseswithmembers class app.linkpoint.viewer.** { kotlinx.serialization.KSerializer serializer(...); }
-keep class com.google.android.filament.filamat.** { *; }
-keep class app.linkpoint.viewer.voice.NativeVoiceApmBridge { *; }
-keep class app.linkpoint.viewer.world.NativeTextureCompressor { *; }
# Room instantiates generated database implementations reflectively
# (<Database>_Impl via Room.getGeneratedImplementation), including
# WorkManager's WorkDatabase_Impl behind the Glance Presence widget.
# Without these keeps R8 removes the _Impl constructor and the release
# build dies pre-splash in WorkManager's content provider, before
# Application.onCreate (issue #577, shipped 2.0.331/2.0.332).
-keep class * extends androidx.room.RoomDatabase { <init>(...); }
-keep class **_Impl { <init>(...); }
-keep @androidx.room.Database class *
