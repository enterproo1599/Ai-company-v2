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
    versionCode = 6
    versionName = "6.0"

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
  description = "v2 compliance gate: parses JUnit XML, enforces Class#method proof for DONE rows, rejects prose evidence, detects @Ignore/Assume, and checks tool_parity.json."
  dependsOn("testDebugUnitTest")
  val overrideLedger = providers.gradleProperty("ledgerFile").orNull
  val requireNoTodos = providers.gradleProperty("requireNoTodos").orNull?.toBooleanStrictOrNull() ?: false
  val ledgerFile = if (overrideLedger != null) file(overrideLedger) else rootProject.file("COMPLIANCE_LEDGER.md")
  val parityFile = layout.projectDirectory.file("src/main/assets/tool_parity.json").asFile
  val testDir = layout.projectDirectory.dir("src/test").asFile
  val junitDir = layout.buildDirectory.dir("test-results/testDebugUnitTest").get().asFile
  val mainDir = layout.projectDirectory.dir("src/main/java").asFile
  doLast {
    require(ledgerFile.exists()) { "COMPLIANCE_LEDGER.md is missing at ${ledgerFile.absolutePath}." }

    // 1. Parse JUnit XML results into map: "SimpleClass#method" -> status ("PASS" | "FAIL" | "SKIP")
    val xmlFiles = junitDir.walkTopDown().filter { it.isFile && it.name.startsWith("TEST-") && it.extension == "xml" }.toList()
    val testResults = mutableMapOf<String, String>()
    val dbf = javax.xml.parsers.DocumentBuilderFactory.newInstance()
    for (xf in xmlFiles) {
      val doc = dbf.newDocumentBuilder().parse(xf)
      val nodes = doc.getElementsByTagName("testcase")
      for (i in 0 until nodes.length) {
        val el = nodes.item(i) as org.w3c.dom.Element
        val cls = el.getAttribute("classname").substringAfterLast('.')
        val method = el.getAttribute("name")
        val failed = el.getElementsByTagName("failure").length > 0 || el.getElementsByTagName("error").length > 0
        val skipped = el.getElementsByTagName("skipped").length > 0
        val status = when {
          failed -> "FAIL"
          skipped -> "SKIP"
          else -> "PASS"
        }
        testResults["$cls#$method"] = status
        testResults["${el.getAttribute("classname")}#$method"] = status
      }
    }

    val lines = ledgerFile.readLines()
    val todoLines = mutableListOf<String>()
    val invalidDone = mutableListOf<String>()
    val proseRegex = Regex("^(verified|pass|passed|ok|done|existing\\b).*$", RegexOption.IGNORE_CASE)

    for (line in lines) {
      if (!line.trimStart().startsWith("|")) continue
      val cols = line.split("|").map { it.trim() }
      if (cols.size < 7) continue
      val id = cols[1]
      val req = cols[2]
      val status = cols[3]
      val testCell = cols[5].replace("`", "").trim()
      val evidenceCell = cols[6].replace("`", "").trim()
      if (id == "ID" || id.startsWith("---")) continue
      when (status) {
        "TODO" -> todoLines.add("$id: $req")
        "DONE" -> {
          val refs = testCell.split(",", ";").map { it.trim() }.filter { it.isNotEmpty() && !it.equals("N/A", true) }
          if (refs.isEmpty() || refs.any { !it.contains("#") }) {
            invalidDone.add("$id: DONE row must name exact Class#method test(s), got '$testCell'")
          } else {
            for (ref in refs) {
              val normRef = ref.substringAfterLast('.').let { tail ->
                if (ref.contains('#')) {
                  val c = ref.substringBefore('#').substringAfterLast('.')
                  val m = ref.substringAfter('#')
                  "$c#$m"
                } else tail
              }
              val result = testResults[ref] ?: testResults[normRef]
              if (result != "PASS") {
                invalidDone.add("$id: test '$ref' status in JUnit XML is '${result ?: "MISSING"}'")
              }
            }
          }
          val looksProse = evidenceCell.isBlank() || evidenceCell == "—" || evidenceCell == "-" ||
            (proseRegex.matches(evidenceCell) && !evidenceCell.contains("→") && !evidenceCell.contains("->") && !evidenceCell.contains("gradlew"))
          if (looksProse || (!evidenceCell.contains("→") && !evidenceCell.contains("->") && !evidenceCell.contains("gradlew"))) {
            invalidDone.add("$id: Evidence must include command → result excerpt, got '$evidenceCell'")
          }
        }
        "PARTIAL" -> {
          if (evidenceCell.isBlank() || evidenceCell == "—" || evidenceCell == "-") {
            invalidDone.add("$id: PARTIAL row must state exact reason in Evidence column")
          }
        }
      }
    }

    // 2. Check for @Ignore or Assume.* skips in src/test
    val testFiles = testDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    val skipAnnotations = mutableListOf<String>()
    testFiles.forEach { f ->
      f.readLines().forEachIndexed { idx, l ->
        val t = l.trim()
        if (!t.startsWith("//") && (t.contains("@Ignore") || t.contains("Assume.assume"))) {
          skipAnnotations.add("${f.name}:${idx + 1}: $t")
        }
      }
    }

    // 3. Cross-check tool_parity.json active tools exist in main sources
    require(parityFile.exists()) { "app/src/main/assets/tool_parity.json is missing." }
    val parityText = parityFile.readText()
    require(parityText.contains("\"entries\"")) { "tool_parity.json missing entries array." }
    val mainSources = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.joinToString("\n") { it.readText() }
    val activeToolRegex = Regex("\"status\"\\s*:\\s*\"ACTIVE\"")
    val toolsArrayRegex = Regex("\"tools\"\\s*:\\s*\\[(.*?)\\]")
    val missingTools = mutableListOf<String>()
    parityText.lines().forEach { pl ->
      if (activeToolRegex.containsMatchIn(pl)) {
        val m = toolsArrayRegex.find(pl)
        val rawTools = m?.groupValues?.getOrNull(1).orEmpty()
        Regex("\"([^\"]+)\"").findAll(rawTools).forEach { tm ->
          val toolName = tm.groupValues[1]
          if (!mainSources.contains("\"$toolName\"")) {
            missingTools.add(toolName)
          }
        }
      }
    }

    val errors = buildList {
      if (requireNoTodos && todoLines.isNotEmpty()) {
        add("COMPLIANCE_LEDGER.md still has ${todoLines.size} TODO line(s):\n" + todoLines.joinToString("\n") { "  - $it" })
      }
      if (invalidDone.isNotEmpty()) {
        add("Invalid DONE/PARTIAL rows:\n" + invalidDone.joinToString("\n") { "  - $it" })
      }
      if (skipAnnotations.isNotEmpty()) {
        add("Found @Ignore or Assume skips:\n" + skipAnnotations.joinToString("\n") { "  - $it" })
      }
      if (missingTools.isNotEmpty()) {
        add("tool_parity.json active tools missing in src/main:\n" + missingTools.joinToString("\n") { "  - $it" })
      }
    }
    if (errors.isNotEmpty()) {
      throw GradleException("Compliance verification v2 failed:\n" + errors.joinToString("\n\n"))
    }
    println("verifyCompliance v2 PASSED: xmlTests=${testResults.size / 2}, openTodos=${todoLines.size}, invalidDone=0, skips=0, missingTools=0.")
  }
}

