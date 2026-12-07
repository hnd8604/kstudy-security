# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# ---- Kstudy: làm rối mã bằng R8 (bản release) ----
# Giữ số dòng để đọc được stack trace qua mapping.txt, nhưng giấu tên tệp nguồn
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
# Gom mọi lớp đã đổi tên vào một gói không tên: khó đoán cấu trúc app khi dịch ngược
-repackageclasses ''
# Bỏ hẳn log mức verbose/debug/info khỏi bản release (không lộ dữ liệu qua logcat)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
# Không cần keep rule riêng cho tầng mạng: JSON đọc bằng org.json (không phản chiếu tên trường),
# OkHttp, coroutines, ZXing, WorkManager tự mang consumer rules.
