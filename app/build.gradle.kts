import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ksp)
}

// Lookup service address and keys, from local.properties (not in git).
val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
  namespace = "pl.ninozaur.audiobooks"
  compileSdk = 37
  defaultConfig {
    applicationId = "pl.ninozaur.audiobooks"
    minSdk = 26
    targetSdk = 37
    versionCode = 3
    versionName = "1.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    // The lookup service: address and key from local.properties (not in git). Without them the
    // app plays everything, but finds no series or covers online.
    buildConfigField("String", "LOOKUP_API_URL", "\"${local.getProperty("LOOKUP_API_URL", "")}\"")
    buildConfigField("String", "LOOKUP_API_KEY", "\"${local.getProperty("LOOKUP_API_KEY", "")}\"")
    // The commit built, for bug reports.
    val commit = runCatching {
      providers.exec { commandLine("git", "rev-parse", "--short", "HEAD"); isIgnoreExitValue = true }.standardOutput.asText.get().trim()
    }.getOrDefault("")
    buildConfigField("String", "GIT_COMMIT", "\"$commit\"")
    // Whisper (spoken-language detection) is built for 64-bit ARM phones only.
    ndk { abiFilters += "arm64-v8a" }
  }
  // The Google Play upload key, from ~/.gradle/gradle.properties (not in git). Without it the release
  // build is left unsigned.
  val uploadStore = providers.gradleProperty("ninozaurUploadStoreFile").orNull
  if (uploadStore != null) signingConfigs.create("release") {
    storeFile = file(uploadStore)
    storePassword = providers.gradleProperty("ninozaurUploadPassword").get()
    keyAlias = providers.gradleProperty("ninozaurUploadKeyAlias").get()
    keyPassword = providers.gradleProperty("ninozaurUploadPassword").get()
  }
  ndkVersion = "30.0.16248370"
  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/CMakeLists.txt")
      version = "4.1.2"
    }
  }

  // Two editions: "full", to install yourself, with "Find to buy" links to shops; "store", for
  // Google Play.
  flavorDimensions += "sources"
  productFlavors {
    create("full") {
      dimension = "sources"
      buildConfigField("boolean", "SHOPS", "true")
      // Optional: a key for which the lookup service also asks Audible (for builds you install yourself).
      local.getProperty("LOOKUP_API_FULL_KEY")?.let { buildConfigField("String", "LOOKUP_API_KEY", "\"$it\"") }
    }
    create("store") {
      dimension = "sources"
      buildConfigField("boolean", "SHOPS", "false")
    }
  }

  buildTypes {
    // Debug builds install beside the Play Store copy (their own app id and data), so a phone can
    // keep its everyday copy while trying a build.
    debug {
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-debug"
      resValue("string", "app_name", "Clever Audiobooks (debug)")
    }
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfigs.findByName("release")?.let { signingConfig = it }
    }
    // The release build, shrunk the same way, signed with the debug key and installed beside the
    // everyday copy (its own app id and data), to try before a release.
    create("shrunk") {
      initWith(getByName("release"))
      signingConfig = signingConfigs.getByName("debug")
      applicationIdSuffix = ".shrunk"
      versionNameSuffix = "-shrunk"
      resValue("string", "app_name", "Clever Audiobooks (shrunk)")
      matchingFallbacks += "release"
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = true
    resValues = true
    shaders = false
  }

  // The model is read whole into memory; stored, it copies out of the APK quickly.
  androidResources {
    noCompress += "bin"
    // English and Polish, listed for the phone's per-app language setting (Android 13+).
    generateLocaleConfig = true
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  jvmToolchain(21)
}

// Whisper's smallest multilingual model (spoken-language detection), shipped in the app. Fetched
// at build time and checked, not kept in git.
val fetchWhisperModel by tasks.registering {
  // A plain File: the configuration cache can't keep references to the build script.
  val f = layout.projectDirectory.file("src/main/assets/whisper/ggml-tiny-q5_1.bin").asFile
  outputs.file(f)
  doLast {
    val sha = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"
    fun digest(file: File) = MessageDigest.getInstance("SHA-256").let { md ->
      file.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
      md.digest().joinToString("") { "%02x".format(it) }
    }
    if (f.exists() && digest(f) == sha) return@doLast
    f.parentFile.mkdirs()
    URI("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin").toURL()
      .openStream().use { i -> f.outputStream().use { i.copyTo(it) } }
    check(digest(f) == sha) { "The Whisper model didn't download correctly" }
  }
}
tasks.named("preBuild") { dependsOn(fetchWhisperModel) }

dependencies {
  implementation("pl.ninozaur.libs:sound")
  implementation("pl.ninozaur.libs:media")
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, Android runner
  testImplementation("org.json:json:20250517")  // org.json is only a stub on the JVM
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  implementation(libs.media3.exoplayer)
  implementation(libs.media3.session)
  implementation(libs.media3.datasource.okhttp)
  implementation(libs.room.runtime)
  implementation(libs.room.ktx)
  ksp(libs.room.compiler)
  implementation(libs.okhttp)
  implementation(libs.coil.compose)
  // Covers from the internet (the cover chooser); without it Coil shows only files on the phone.
  implementation(libs.coil.network)
  implementation(libs.work.runtime)
  implementation(libs.compose.icons.extended)
  implementation(libs.documentfile)
  // Windows / macOS / NAS file sharing (SMB 2/3); BouncyCastle for the MD4 that NTLM logins need,
  // which Android doesn't have; dcerpc to list a computer's shares.
  implementation(libs.smbj)
  implementation(libs.dcerpc)
  implementation(libs.bouncycastle)
  implementation(libs.browser)
  implementation(libs.coroutines.guava)
  // Sync between devices: Google sign-in for the app's own hidden folder in the listener's Drive.
  implementation(libs.play.services.auth)
  implementation(libs.coroutines.play.services)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)
}
