# kotlinx.serialization keeps its own generated serializers via consumer rules;
# nothing app-specific is reflected on.

# The UniFFI bindings reach Rust through JNA, which resolves classes, methods and
# struct fields by name at runtime. R8 renaming any of them breaks loading with
# "Can't obtain peer field ID for class com.sun.jna.Pointer" (the JNA AAR ships
# no consumer rules of its own), so the bindings and JNA stay as generated.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-dontwarn java.awt.**

# Both packages are generated from rust/mobile: io.github.serabin1.rssreader.core.rust
# is the facade, uniffi.rss_reader_core the shared types it references.
-keep class io.github.serabin1.rssreader.core.rust.** { *; }
-keep class uniffi.** { *; }

# Readability4J logs through slf4j. The app ships no binding on purpose (slf4j
# falls back to its no-op logger on Android), so R8 shouldn't look for one.
-dontwarn org.slf4j.impl.StaticLoggerBinder
