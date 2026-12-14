// Root build: plugins are declared here and applied per module.
// AGP 9 ships built-in Kotlin support; declaring the Kotlin plugin here only pins the
// Kotlin Gradle Plugin version on the build classpath.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}
