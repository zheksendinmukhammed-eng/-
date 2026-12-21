# EmulatorJS loads its own scripts at runtime from assets; keep the JavascriptInterface visible.
-keepclassmembers class com.sega.emulator.MainActivity$JsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
