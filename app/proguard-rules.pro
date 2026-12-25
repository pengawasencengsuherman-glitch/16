# Preserve line numbers for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Room database & entities (generated implementations referenced reflectively by Room.databaseBuilder)
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep @androidx.room.Entity class * {
    <fields>;
    <init>(...);
}
-keep @androidx.room.Dao interface * { *; }
-dontwarn androidx.room.paging.**

# Preserve enum values()/valueOf() used by Room status mapping & codec deserializers
-keepclassmembers enum com.example.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# OkHttp optional TLS provider classes not bundled on Android
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**

# Preserve Kotlin Metadata for Compose/Room/coroutines compatibility
-keep class kotlin.Metadata { *; }

# Preserve generic signatures, annotations, and exceptions for Firestore/Firebase/R8 Full Mode reflection
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,Exceptions

# Explicit keep for app entrypoints and AndroidViewModel reflective constructor
-keep class com.example.ZuhriApp { *; }
-keep class com.example.MainActivity { *; }
-keep class com.example.ui.ZuhriViewModel {
    public <init>(android.app.Application);
}
-keep class com.example.service.** { *; }

# Firestore data models deserialized reflectively via DocumentSnapshot.toObject()
-keep class com.example.data.cloud.** { *; }
-keepclassmembers class com.example.data.cloud.** {
    public <init>();
    public <init>(...);
    <fields>;
    <methods>;
}

# Preserve Firebase/Credential Manager helpers & SDK startup/App Check reflection
-keep class com.example.firebase.** { *; }
-keep class com.google.firebase.appcheck.** { *; }
-keep class com.google.firebase.components.** { *; }
-keep class com.google.firebase.provider.** { *; }
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class androidx.datastore.preferences.** { *; }

# Suppress harmless optional-dependency warnings in Firebase, Credential Manager, and Google ID
-dontwarn com.google.firebase.**
-dontwarn androidx.credentials.**
-dontwarn com.google.android.libraries.identity.googleid.**
-dontwarn com.google.android.gms.**


