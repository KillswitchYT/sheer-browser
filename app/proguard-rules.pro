# Rules for the optimized build, which is the real app. Compose and the backdrop library bring their own consumer rules.
-dontwarn org.jetbrains.annotations.**
-dontwarn javax.annotation.**

# GeckoView is called from native code by name. Its own consumer rules cover this; these two lines are a belt-and-braces guard
# (unverified on a device, see TESTING.md).
-keep class org.mozilla.gecko.** { *; }
-keep class org.mozilla.geckoview.** { *; }

# A crash trace must stay readable: keep the file names and line numbers. CI also publishes mapping.txt with every release.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Tor mode: the Tor library is called from native code by name, and its control library is used by reflection-free but name-bound code.
-keep class org.torproject.jni.** { *; }
-keep class net.freehaven.tor.control.** { *; }
-dontwarn org.torproject.**
-dontwarn net.freehaven.**

# jlibtorrent: the native library looks these up by name.
-keep class com.frostwire.jlibtorrent.** { *; }
-dontwarn com.frostwire.jlibtorrent.**
