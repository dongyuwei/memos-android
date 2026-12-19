plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "io.github.dongyuwei.memos"
  compileSdk = 36
  defaultConfig {
    applicationId = "io.github.dongyuwei.memos"
    minSdk = 30
    targetSdk = 36
    // CI passes -PversionName/-PversionCode (e.g. from git run number).
    versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
    versionName = (project.findProperty("versionName") as String?) ?: "0.1.0"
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
  testOptions {
    unitTests.isIncludeAndroidResources = true
  }
  packaging {
    resources.excludes += setOf("META-INF/*.version", "META-INF/DEPENDENCIES")
  }
}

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