plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "io.github.dongyuwei.memos"
  compileSdk = 36
  ndkVersion = "28.2.13676358"
  defaultConfig {
    applicationId = "io.github.dongyuwei.memos"
    minSdk = 30
    targetSdk = 36
    // 语音输入（tinyasr）只构建 arm64：小米 10 Pro 与 arm64 模拟器都够用。
    ndk { abiFilters += listOf("arm64-v8a") }
    // CI passes -PversionName/-PversionCode (e.g. from git run number).
    // 本地构建的默认值：发过一版给真机就要升 versionCode，否则同名同号看不出装的是新包。
    versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 3
    versionName = (project.findProperty("versionName") as String?) ?: "0.2.1"
  }

  signingConfigs {
    getByName("debug") {
      // Fixed committed debug key: local and CI builds share one signature,
      // so updates install over each other without uninstalling.
      storeFile = rootProject.file("debug.keystore")
      storePassword = "samadhi-debug"
      keyAlias = "samadhi-debug"
      keyPassword = "samadhi-debug"
    }
    // Release signing from environment (CI decodes the keystore from repo
    // secrets); falls back to the debug key so the APK is always installable.
    create("release") {
      val ksPath = System.getenv("MEMOS_KEYSTORE_PATH")
      val ksPass = System.getenv("MEMOS_KEYSTORE_PASSWORD")
      val ksAlias = System.getenv("MEMOS_KEY_ALIAS")
      if (ksPath != null && ksPass != null && ksAlias != null) {
        storeFile = file(ksPath)
        storePassword = ksPass
        keyAlias = ksAlias
        keyPassword = System.getenv("MEMOS_KEY_PASSWORD") ?: ksPass
      }
    }
  }

  buildTypes {
    debug {
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-debug"
    }
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = if (System.getenv("MEMOS_KEYSTORE_PATH") != null) {
        signingConfigs.getByName("release")
      } else {
        signingConfigs.getByName("debug")
      }
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/CMakeLists.txt")
      version = "3.22.1"
    }
  }
  testOptions {
    unitTests.isIncludeAndroidResources = true
  }
  packaging {
    resources.excludes += setOf("META-INF/*.version", "META-INF/DEPENDENCIES")
  }
}

// tinyasr 静态库（Rust 交叉编译）：脚本内部有 stamp 判断，产物新鲜时瞬时退出。
// 挂在 preBuild 上，保证 CMake 配置时 libs/arm64-v8a/libtinyasr.a 已就位。
val buildTinyAsr by tasks.registering(Exec::class) {
  commandLine("bash", rootProject.file("scripts/build-tinyasr.sh").absolutePath)
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(buildTinyAsr) }

dependencies {
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.markwon.core)
  implementation(libs.markwon.tables)
  debugImplementation(libs.androidx.compose.ui.tooling)
  implementation(libs.markwon.core)
  implementation(libs.markwon.tables)
  testImplementation(libs.junit)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
}