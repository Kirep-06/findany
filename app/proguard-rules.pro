# Keep Shizuku UserService entry point instantiated via reflection by Shizuku server
-keep class com.findany.app.data.shizuku.ChatDirectoryService {
    public <init>(...);
}
-keep class com.findany.app.data.shizuku.IChatDirectoryService** { *; }
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
