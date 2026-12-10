// AGP owns Kotlin compilation. Its embedded Kotlin version must match the Compose compiler.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.compose.compiler) apply false
}
