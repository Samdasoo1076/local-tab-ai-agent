# R8 / resource shrinking rules — 탭 에이전트 (kr.leejimin.localaiagent)
# v1.0.2: keep only what the platform or a reflective lookup really needs.

# ---------------------------------------------------------------- entry points
-keep class kr.leejimin.localaiagent.MainActivity { *; }
-keep class kr.leejimin.localaiagent.AgentApplication { *; }
-keep class kr.leejimin.localaiagent.server.BridgeService { *; }
-keep class kr.leejimin.localaiagent.tools.ReminderReceiver { *; }
-keep class kr.leejimin.localaiagent.platform.InstallResultReceiver { *; }

# ComponentActivity + Compose setContent keep the activity's no-arg constructor through the
# default manifest rules, but the ViewModel is built by the default factory using
# getConstructor(Application::class.java) — reflection R8 cannot see.
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(android.app.Application);
}

# BuildConfig.VERSION_NAME is read at runtime for the update check.
-keep class kr.leejimin.localaiagent.BuildConfig { *; }

# Kept so a crash report still names the frame.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---------------------------------------------------------------- libraries
# Jsoup: HTML → text only, no reflection; it does reference optional JDK XML/AWT classes.
-dontwarn org.jsoup.**
-dontwarn javax.annotation.**
-dontwarn org.jspecify.**

# kotlinx-coroutines finds its Android dispatcher through ServiceLoader.
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }
-keep class kotlinx.coroutines.android.AndroidExceptionPreHandler { *; }
-dontwarn kotlinx.coroutines.**

# Compose ships its own consumer rules. ui-tooling is debug-only, so nothing to keep here.

# ---------------------------------------------------------------- logging
# Debug/info chatter is dropped from release builds; warnings and errors stay in logcat.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
