plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.vnscreenreader"

    // Biên dịch với Android 17 QPR1 (API 37.1): Compose 1.13 (BOM 2026.11.01 trở đi, nay là 2026.12.00) đòi compileSdk 37.1, là bản nhỏ của API 37 nên
    // khai báo bằng minorApiLevel (AGP >= 8.13), không viết được thành một số nguyên. Máy dựng cần gói "Android SDK Platform 37.1"
    // (workflow CI cài ở bước riêng; AGP cũng tự tải gói còn thiếu). Hoàn tác về Compose cũ: composeBom = "2026.09.00" và compileSdk = 37.
    // targetSdk giữ 36 (đạt yêu cầu Google Play từ 31/8/2026) cho tới khi đã kiểm thử hành vi mới của Android 17 trên thiết bị thật.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.vnscreenreader"
        minSdk = 35 // Android 15+: bỏ mọi nhánh tương thích cũ; ngôn ngữ theo ứng dụng có sẵn trong hệ thống
        targetSdk = 36
        versionCode = 82
        versionName = "2.37.0"
    }

    // Ký bản release: chỉ khi đủ 4 biến môi trường (CI secrets / máy cá nhân). Khóa KHÔNG nằm trong repo.
    // Thiếu biến thì build release vẫn chạy nhưng ra APK chưa ký (không cài được) — an toàn, không lộ khóa.
    val keystorePath = System.getenv("RELEASE_KEYSTORE_PATH")
    val keystorePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
    val keyAliasName = System.getenv("RELEASE_KEY_ALIAS")
    val keyPasswordValue = System.getenv("RELEASE_KEY_PASSWORD")
    val hasReleaseSigning = listOf(keystorePath, keystorePassword, keyAliasName, keyPasswordValue)
        .all { !it.isNullOrBlank() }
    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasName
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        debug {
            // Giả lập ngôn ngữ (en-XA chữ dài/có dấu, ar-XB đảo chiều RTL) để soát lỗi vỡ chữ trước khi phát hành.
            isPseudoLocalesEnabled = true
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
    }

    // jvmTarget của Kotlin tự lấy theo targetCompatibility (built-in Kotlin) nên không cần jvmToolchain.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // Tự sinh locales_config.xml từ các thư mục values-xx: ngôn ngữ theo ứng dụng trong Cài đặt hệ thống.
    androidResources {
        generateLocaleConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    // ML Kit chạy trên máy với mô hình ĐÓNG GÓI SẴN trong APK (không tải thêm, không cần mạng). Mạng chỉ dành cho AI đám mây tùy chọn (network_security_config.xml).
    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.text.recognition.chinese)
    implementation(libs.mlkit.image.labeling)
    implementation(libs.mlkit.objectdetection)
    implementation(libs.mlkit.barcode.scanning)

    // Dịch tự động (v2.36.0). Khác các thư viện trên: mô hình dịch KHÔNG đóng gói trong APK mà tải một lần cho mỗi ngôn ngữ (~30 MB) khi người dùng bật dịch hoặc bấm tải
    // gói; sau đó dịch hoàn toàn trên máy. Nhận diện ngôn ngữ dùng bản mô hình gói sẵn.
    implementation(libs.mlkit.translate)
    implementation(libs.mlkit.language.id)

    // Camera nhận diện (CameraX): xem trước, phân tích khung hình liên tục và chụp một ảnh.
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    testImplementation(libs.junit)
    // org.json thật để test bộ phân tích script (android.jar chỉ có bản stub).
    testImplementation(libs.org.json)
}
