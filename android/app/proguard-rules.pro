
# BouncyCastle uses reflection/service loaders; keep provider classes.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
# JSON models are hand-parsed; keep app classes referenced by services.
-keep class com.gnet.app.service.** { *; }

-keep class org.drinkless.tdlib.** { *; }
