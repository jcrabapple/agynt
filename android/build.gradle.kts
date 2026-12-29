// AGP 9 compiles Kotlin itself; keep the Kotlin Gradle Plugin on the build
// classpath at 2.4.21 (matching Gravity Well) so compose compiler and
// serialization plugins share one Kotlin toolchain.
buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.compiler) apply false
}
