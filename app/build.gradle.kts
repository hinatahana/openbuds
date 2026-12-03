plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.atri.openbuds"
    compileSdk = 34

    lint {
        // CI 上 lintVital 会额外拉 com.android.tools:sdk-common，慢且容易被镜像拖挂。
        // 需要体检时手动跑 ./gradlew :app:lint。
        checkReleaseBuilds = false
        abortOnError = false
    }

    defaultConfig {
        applicationId = "dev.atri.openbuds"
        minSdk = 26
        targetSdk = 34
        versionCode = 36
        versionName = "0.18.2"
    }

    // 签名：
    //  * 本地默认复用 debug keystore（与既有包同签名，adb install -r 覆盖不丢数据）
    //  * 设了 RELEASE_KEYSTORE / RELEASE_KEYSTORE_PASSWORD 等环境变量就用正式签名（CI 用这个）
    //  ⚠️ 正式 keystore 绝不进仓库：debug keystore 是公开口令，谁都能签一个"升级包"覆盖你的 App。
    val releaseStore = System.getenv("RELEASE_KEYSTORE")
    signingConfigs {
        getByName("debug") {
            storeFile = file(System.getProperty("user.home") + "/.android/debug.keystore")
        }
        if (!releaseStore.isNullOrBlank()) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // 关键：debug 构建带 Compose 编译器插桩 + ART 全量校验，性能评估会失真。
            // R8 开着，才能拿到真实帧数据。
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
    packaging { resources.excludes += "/META-INF/*" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation(platform("androidx.compose:compose-bom:2024.02.02"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
}
