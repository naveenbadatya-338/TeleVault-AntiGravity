# Keep TDLib JNI classes & fields accessed by native code
-keep class org.drinkless.tdlib.** { *; }
-keepclassmembers class org.drinkless.tdlib.** { *; }
-dontwarn org.drinkless.tdlib.**

# Keep TDLib KTX wrapper
-keep class io.github.tdlibandroid.ktx.** { *; }

# Keep Room entities/DAOs
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
