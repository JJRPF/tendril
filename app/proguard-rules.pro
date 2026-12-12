# OkHttp and coroutines ship their own rules. The JDK XML parser is part of the platform.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep exception class names readable in the diagnostics log.
-keepnames class com.jjrpf.tendril.** extends java.lang.Throwable
