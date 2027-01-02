# The engine calls these by name from C++.
-keep class run.hexposure.engine.Native { *; }
-keep interface run.hexposure.engine.Native$Target { *; }
-keepclassmembers class * implements run.hexposure.engine.Native$Target {
    public void onProgress(int, int, int, float);
    public void onPreview(int, int, int, byte[]);
    public void onFrame(int, int, int, int, byte[]);
    public void onSound(int, int, float[]);
}
-keep class run.hexposure.engine.WordsNative { *; }
