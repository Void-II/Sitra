
# BouncyCastle uses reflection/service loaders; keep provider classes.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
# JSON models are hand-parsed; keep app classes referenced by services.
-keep class com.gnet.app.service.** { *; }

# Chaquopy runtime + Python-called bridge (reflection/JNI).
-keep class com.chaquo.python.** { *; }
-keep class com.gnet.app.telegram.RelayBridge { *; }
-dontwarn com.chaquo.python.**
