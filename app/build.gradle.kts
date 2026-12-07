import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.gms.google.services)
}

// Cấu hình kết nối máy chủ đọc từ local.properties (không commit) hoặc -P khi build:
//   kstudy.apiBaseUrl = https://10.0.2.2:8443/api/        (bắt buộc https://)
//   kstudy.apiPins    = sha256/<pin server>,sha256/<pin CA> (in ra bởi backend/scripts/gen-certs.sh)
//   kstudy.caCert     = ../backend/certs/ca.crt            (chứng chỉ CA riêng của server)
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
fun kstudyProp(name: String, default: String): String =
    (project.findProperty(name) as String?) ?: localProps.getProperty(name) ?: default

val apiBaseUrl = kstudyProp("kstudy.apiBaseUrl", "https://10.0.2.2:8443/api/")
val apiPins = kstudyProp("kstudy.apiPins", "")
require(apiBaseUrl.startsWith("https://")) { "kstudy.apiBaseUrl phải bắt đầu bằng https:// (không dùng http)" }
// Chuỗi đi vào mã Java sinh ra: chỉ cho ký tự an toàn
require(Regex("^[A-Za-z0-9:/._\\-\\[\\]]+$").matches(apiBaseUrl)) { "kstudy.apiBaseUrl có ký tự không hợp lệ" }
require(Regex("^[A-Za-z0-9+/=,]*$").matches(apiPins.replace("sha256/", ""))) { "kstudy.apiPins sai định dạng" }

// Chép chứng chỉ CA của server vào res/raw/kstudy_ca lúc build. Không có tệp thì sinh tệp rỗng:
// app vẫn build được nhưng sẽ từ chối kết nối (không bao giờ tự quay về tin mọi chứng chỉ).
abstract class CopyCaCertTask : DefaultTask() {
    @get:InputFiles @get:Optional @get:PathSensitive(PathSensitivity.NONE)
    abstract val caCert: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val raw = outputDir.get().dir("raw").asFile.apply { mkdirs() }
        val target = File(raw, "kstudy_ca.crt")
        val source = caCert.files.firstOrNull { it.isFile }
        if (source != null) source.copyTo(target, overwrite = true) else target.writeText("")
    }
}

val copyCaCert = tasks.register<CopyCaCertTask>("copyKstudyCaCert") {
    caCert.from(rootProject.file(kstudyProp("kstudy.caCert", "backend/certs/ca.crt")))
    outputDir.set(layout.buildDirectory.dir("generated/kstudyCa/res"))
}

android {
    namespace = "vn.edu.actvn.kstudy"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "vn.edu.actvn.kstudy"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
        buildConfigField("String", "API_PINS", "\"$apiPins\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            // R8: thu nhỏ, tối ưu và làm rối tên lớp/hàm, bỏ tài nguyên không dùng
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    sourceSets {
        // Fakes and sample data shared by the JVM unit tests and the on-device UI tests
        getByName("test").kotlin.directories.add("src/sharedTest/java")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/java")
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.res?.addGeneratedSourceDirectory(copyCaCert, CopyCaCertTask::outputDir)
    }
}

dependencies {
    implementation(libs.okhttp)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.ai)
    implementation(libs.material)
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.mindrot:jbcrypt:0.4")

    // Lets a debug build pass Firebase App Check (required by Firebase AI Logic) with a debug token
    debugImplementation(libs.firebase.appcheck.debug)
    releaseImplementation(libs.firebase.appcheck.playintegrity)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.arch.core.testing)
    // Only used by tests, to read back the .xlsx files written by XlsxWriter
    testImplementation(libs.apache.poi.ooxml)
    // Test tầng mạng: máy chủ HTTPS giả, chứng chỉ tự cấp để kiểm SSL pinning; org.json thật (android.jar chỉ có stub)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.org.json)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
