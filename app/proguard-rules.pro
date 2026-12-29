# ProGuard & R8 rules for NoZapret

# Preservation of native method names for JNI
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep native-facing classes, services, data models, and viewmodels to ensure JNI and reflection work
-keep class com.example.nozapret.core.** { *; }
-keep class com.example.nozapret.services.** { *; }
-keep class com.example.nozapret.data.** { *; }
-keep class com.example.nozapret.ui.** { *; }
-keep class com.example.nozapret.MainActivity { *; }
-keep class com.example.nozapret.MainViewModel** { *; }
-keep class com.example.nozapret.NoZapretApp { *; }

# Keep VpnService and its protect method (used via JNI)
-keep class android.net.VpnService {
    public boolean protect(int);
    *;
}

# Keep attributes required for Coroutines, Compose, and Exception stack traces
-keepattributes Signature, InnerClasses, EnclosingMethod, Annotation, *Annotation*, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile

# Optimization settings for R8
-optimizationpasses 5
-dontusemixedcaseclassnames
