import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.naming.ldap.LdapName

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

abstract class PackageProjectLicense : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val license: RegularFileProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun copyLicense() {
        license.get().asFile.copyTo(assets.file("LICENSE").get().asFile, overwrite = true)
    }
}

// Package the canonical policy as paragraphs. No runtime Markdown parser, website or file read.
abstract class PackagePrivacyPolicy : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val policy: RegularFileProperty

    @get:OutputDirectory
    abstract val resources: DirectoryProperty

    @TaskAction
    fun writePolicy() {
        val target = resources.file("values/privacy.xml").get().asFile
        target.parentFile.mkdirs()
        val paragraphs = policy.get().asFile.readLines()
            .filter { it.isNotBlank() && !it.startsWith("# ") }
            .joinToString("\n") { line ->
                val text = line.replace("**", "").removePrefix("- ")
                    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                    .replace("'", "\\'").replace("\"", "\\\"")
                "        <item>\"$text\"</item>"
            }
        target.writeText(
            "<resources>\n    <string-array name=\"app_privacy\" translatable=\"false\">\n" +
                "$paragraphs\n    </string-array>\n</resources>\n"
        )
    }
}

androidComponents.onVariants { variant ->
    val copyLicense = tasks.register<PackageProjectLicense>("package${variant.name.replaceFirstChar(Char::uppercase)}License") {
        license.set(rootProject.layout.projectDirectory.file("LICENSE"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(copyLicense, PackageProjectLicense::assets)
    val policy = tasks.register<PackagePrivacyPolicy>("package${variant.name.replaceFirstChar(Char::uppercase)}Privacy") {
        policy.set(rootProject.layout.projectDirectory.file("PRIVACY.md"))
    }
    variant.sources.res?.addGeneratedSourceDirectory(policy, PackagePrivacyPolicy::resources)
}

android {
    namespace = "app.lumoremote"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // Keep direct APK builds reproducible. Play bundles retain the SDK dependency metadata.
    dependenciesInfo {
        includeInApk = false
    }
    // The receiver fixture issues ephemeral test certificates entirely in memory.
    sourceSets.getByName("test").kotlin.directories.add("src/castTest/java")
    // Exercise menu placement against the public firmware inventories without packaging them.
    sourceSets.getByName("test").resources.directories.add("../docs/reference")
    sourceSets.getByName("androidTest").kotlin.directories.add("src/castTest/java")
    // Only the read-only instrumentation APK needs the public menu inventory on device.
    sourceSets.getByName("androidTest").assets.directories.add("../docs/reference")
    defaultConfig {
        applicationId = "app.lumoremote"
        // Match the first manifest entry so AGP cannot replace an unrelated manual check.
        testInstrumentationRunner = "app.lumoremote.testing.TvPageCheck"
        // Android 10 added the Wi-Fi request that joins a TV's or soundbar's setup network.
        minSdk = 29
        targetSdk = 37
        versionCode = 19
        versionName = "1.8.0"

        // The public model guide is the only source of confirmations. Ship just the model codes.
        val guide = providers.fileContents(rootProject.layout.projectDirectory.file("docs/tv-models.csv"))
        val confirmed = guide.asText.get().lineSequence().drop(1).filter { it.isNotBlank() }.mapNotNull { row ->
            // These three columns are plain fields. The remaining prose can contain quoted commas.
            val (model, _, status) = row.split(',', limit = 4)
            require(model.matches(Regex("[A-Za-z0-9-]+")) && !status.contains('"'))
            model.uppercase().takeIf { status == "Tested and confirmed" }
        }.distinct().sorted().joinToString(",")
        buildConfigField("String", "CONFIRMED_TVS", "\"$confirmed\"")
    }
    val signingVariables = listOf("STORE_FILE", "STORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD")
        .associateWith { providers.environmentVariable("REMOTE_RELEASE_$it").orNull }
    val releaseKey = if (signingVariables.values.all { it == null }) null else {
        require(signingVariables.values.all { !it.isNullOrBlank() }) { "Provide all four release signing variables." }
        val keystore = file(signingVariables.getValue("STORE_FILE")!!).canonicalFile
        require(!keystore.toPath().startsWith(rootProject.projectDir.canonicalFile.toPath())) {
            "Store the release key outside the repository."
        }
        val alias = signingVariables.getValue("KEY_ALIAS")!!
        val password = signingVariables.getValue("STORE_PASSWORD")!!
        val keys = KeyStore.getInstance(keystore, password.toCharArray())
        val cert = keys.getCertificate(alias) as? X509Certificate
        require(keys.isKeyEntry(alias) && cert != null) { "The release key alias must identify a private signing key." }
        val debugCert = LdapName(cert.subjectX500Principal.name).rdns.any {
            it.type.equals("CN", true) && it.value.toString().equals("Android Debug", true)
        }
        require(!debugCert && !alias.equals("androiddebugkey", true)) { "Use a dedicated release signing key." }
        signingConfigs.create("production") {
            storeFile = keystore
            storePassword = password
            keyAlias = alias
            keyPassword = signingVariables.getValue("KEY_PASSWORD")
        }
    }
    buildTypes {
        debug {
            isPseudoLocalesEnabled = true
        }
        release {
            signingConfig = releaseKey
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    lint {
        warningsAsErrors = true
        abortOnError = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.webkit)
    testImplementation(libs.json)
    testImplementation(libs.junit)
}
