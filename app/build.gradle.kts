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

androidComponents.onVariants { variant ->
    val copyLicense = tasks.register<PackageProjectLicense>("package${variant.name.replaceFirstChar(Char::uppercase)}License") {
        license.set(rootProject.layout.projectDirectory.file("LICENSE"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(copyLicense, PackageProjectLicense::assets)
}

android {
    namespace = "app.lumoremote"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildFeatures { compose = true }
    defaultConfig {
        applicationId = "app.lumoremote"
        minSdk = 29
        targetSdk = 37
        versionCode = 6
        versionName = "1.4"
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
    testImplementation(libs.json)
    testImplementation(libs.junit)
}
