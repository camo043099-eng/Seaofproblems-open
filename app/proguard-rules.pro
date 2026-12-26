-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
# WorkManager (Room) crea WorkDatabase_Impl por reflexión: R8 no debe quitarle el constructor.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
# ML Kit (language-id / translate): su registro de componentes se resuelve por reflexión; en release el Factory de LanguageIdentification llegaba nulo.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class com.google.firebase.components.** { *; }
# NewPipeExtractor 0.27.x lee las pistas de audio (xtags) con protobuf-lite, que busca los campos por NOMBRE (reflexión):
# si R8 los renombra, «Field xtags_ not found» y el video llega sin audio ni progresivo.
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
-keep class org.schabi.newpipe.extractor.services.youtube.protos.** { *; }
-keep class com.google.protobuf.** { *; }

# Release: ninguna llamada a Log.* llega al binario (la depuracion en debug no usa estas reglas)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static boolean isLoggable(...);
    public static java.lang.String getStackTraceString(...);
}

# Diccionario japonés (kuromoji): carga sus datos y clases por nombre
-keep class com.atilika.kuromoji.** { *; }
-dontwarn javax.script.**
