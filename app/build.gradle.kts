import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
}

val localProps = Properties().apply {
  val f = rootProject.file("local.properties")
  if (f.isFile) f.inputStream().use { load(it) }
}
val releaseKeystorePath: String? =
  providers.environmentVariable("BROCODE_KEYSTORE_PATH").orNull ?: localProps.getProperty("brocode.keystore.path")
val releaseKeystorePass: String? =
  providers.environmentVariable("BROCODE_KEYSTORE_PASS").orNull ?: localProps.getProperty("brocode.keystore.pass")
val releaseKeyAlias: String? =
  providers.environmentVariable("BROCODE_KEY_ALIAS").orNull ?: localProps.getProperty("brocode.key.alias")
val releaseKeyPass: String? =
  providers.environmentVariable("BROCODE_KEY_PASS").orNull ?: localProps.getProperty("brocode.key.pass")
val releaseKeystoreFile = releaseKeystorePath?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }
val hasReleaseSigning = releaseKeystoreFile != null &&
  releaseKeystoreFile.isFile &&
  !releaseKeystorePass.isNullOrBlank() &&
  !releaseKeyAlias.isNullOrBlank() &&
  !releaseKeyPass.isNullOrBlank()

android {
  namespace = "dev.brocode.terminal"
  compileSdk = 36

  defaultConfig {
    applicationId = "dev.brocode.terminal"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = "0.1.0"

    ndk {
      abiFilters += "arm64-v8a"
    }
  }

  signingConfigs {
    if (hasReleaseSigning) {
      create("release") {
        storeFile = releaseKeystoreFile
        storePassword = releaseKeystorePass
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPass
      }
    }
  }

  dependenciesInfo {
    // Strip proprietary Google Play dependency block (0x504b4453) for F-Droid / IzzyOnDroid & reproducible builds
    includeInApk = false
    includeInBundle = false
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      vcsInfo {
        include = false
      }
      if (hasReleaseSigning) {
        signingConfig = signingConfigs.getByName("release")
      }
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }

  buildFeatures {
    compose = true
    aidl = false
    buildConfig = false
    shaders = false
  }

  androidResources {
    noCompress += listOf("bin", "gz", "tgz")
  }

  packaging {
    jniLibs {
      useLegacyPackaging = true
    }
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.annotation)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.activity.compose)
  implementation(libs.kotlinx.coroutines.android)

  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  debugImplementation(libs.androidx.compose.ui.tooling)

  // Embedded native terminal emulator + view AARs (Apache-2.0, standalone)
  implementation(files("libs/terminal-view-0.118.1.aar", "libs/terminal-emulator-0.118.1.aar"))

  testImplementation("junit:junit:4.13.2")
}
