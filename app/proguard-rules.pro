# Media3 est fourni avec ses propres règles ; on garde juste nos classes lisibles dans les traces.
-keepattributes SourceFile,LineNumberTable
# Le moteur vidéo charge le décodeur FFmpeg par réflexion : ne pas le supprimer.
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-dontwarn org.checkerframework.**
-dontwarn kotlin.**
