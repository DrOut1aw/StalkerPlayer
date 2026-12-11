# Keep Media3 and OkHttp classes for release shrinking
-keep class androidx.media3.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
