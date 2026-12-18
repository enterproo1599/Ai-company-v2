import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.aicompany.qxvnkp"
    minSdk = 26
    targetSdk = 36
    versionCode = 5
    versionName = "5.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      val f = file(keystorePath)
      if (f.exists()) {
        storeFile = f
        storePassword = System.getenv("STORE_PASSWORD")
        keyAlias = "upload"
        keyPassword = System.getenv("KEY_PASSWORD")
      } else {
        storeFile = file("${rootDir}/debug.keystore")
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
      }
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        val localRepo = file("/home/appuser/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7")
        if (localRepo.exists()) {
          it.systemProperty("robolectric.offline", "true")
          it.systemProperty("robolectric.dependency.dir", localRepo.absolutePath)
        }
      }
    }
  }
  sourceSets {
    getByName("test").resources.directories.add("$projectDir/schemas")
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

ksp {
  arg("room.schemaLocation", "$projectDir/schemas")
  arg("room.incremental", "true")
}

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.biometric)
  implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  // implementation(libs.firebase.firestore)
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.koin.android)
  implementation(libs.koin.androidx.compose)
  implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.okhttp.sse)
  implementation(libs.jsoup)
  implementation(libs.exp4j)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.androidx.room.testing)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}

tasks.register("verifyCompliance") {
  group = "verification"
  description = "Verifies COMPLIANCE_LEDGER.md has zero TODOs, DONE rows reference existing tests, tool_parity.json is valid, and no unexcused @Ignore exists."
  val ledgerFile = rootProject.file("COMPLIANCE_LEDGER.md")
  val parityFile = layout.projectDirectory.file("src/main/assets/tool_parity.json").asFile
  val testDir = layout.projectDirectory.dir("src/test").asFile
  doLast {
    require(ledgerFile.exists()) { "COMPLIANCE_LEDGER.md is missing at project root." }
    val lines = ledgerFile.readLines()
    val todoLines = mutableListOf<String>()
    val missingTests = mutableListOf<String>()
    val testFiles = testDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    val testFilesText = testFiles.joinToString("\n") { it.readText() }

    for (line in lines) {
      if (!line.trimStart().startsWith("|")) continue
      val cols = line.split("|").map { it.trim() }
      if (cols.size < 7) continue
      val id = cols[1]
      val status = cols[3]
      val testName = cols[5]
      if (id == "ID" || id.startsWith("---")) continue
      when (status) {
        "TODO" -> todoLines.add("$id: ${cols[2]}")
        "DONE" -> {
          val candidate = testName.replace("`", "").trim()
          if (candidate.isBlank() || candidate == "—" || candidate == "-") {
            missingTests.add("$id: DONE row has no test name")
          } else {
            val tokens = candidate.split(",", " ", ";").map { it.trim() }.filter { it.length >= 3 && !it.equals("N/A", true) }
            if (tokens.none { tok -> testFilesText.contains(tok) }) {
              missingTests.add("$id: referenced test '$candidate' not found under app/src/test")
            }
          }
        }
      }
    }

    require(parityFile.exists()) { "app/src/main/assets/tool_parity.json is missing." }
    val parityText = parityFile.readText()
    require(parityText.contains("\"entries\"")) { "tool_parity.json missing entries array." }

    val ignoredTests = mutableListOf<String>()
    testFiles.forEach { f ->
      f.readLines().forEachIndexed { idx, l ->
        if (l.contains("@Ignore")) {
          ignoredTests.add("${f.name}:${idx + 1}: ${l.trim()}")
        }
      }
    }

    val errors = buildList {
      if (todoLines.isNotEmpty()) {
        add("COMPLIANCE_LEDGER.md still has ${todoLines.size} TODO line(s):\n" + todoLines.joinToString("\n") { "  - $it" })
      }
      if (missingTests.isNotEmpty()) {
        add("DONE rows missing real tests:\n" + missingTests.joinToString("\n") { "  - $it" })
      }
      if (ignoredTests.isNotEmpty()) {
        add("Found @Ignore test annotations:\n" + ignoredTests.joinToString("\n") { "  - $it" })
      }
    }
    if (errors.isNotEmpty()) {
      throw GradleException("Compliance verification failed:\n" + errors.joinToString("\n\n"))
    }
    println("verifyCompliance PASSED: 0 TODOs, all DONE tests found, tool_parity.json present, 0 @Ignore annotations.")
  }
}

