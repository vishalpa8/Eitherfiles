# rar_jni.cpp finds these classes and methods by name.
-keep class app.aetherfiles.core.archive.RarNative { native <methods>; }
-keep class app.aetherfiles.core.archive.RarCallbacks {
    java.lang.String password();
    boolean onData(byte[], int);
    void missingVolume(java.lang.String);
}
-keep class * extends app.aetherfiles.core.archive.RarCallbacks {
    java.lang.String password();
    boolean onData(byte[], int);
    void missingVolume(java.lang.String);
}
