plugins {
    id("com.android.application") version "9.5.1" apply false
    // Pins the Kotlin version used by AGP's built-in Kotlin support.
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("com.google.devtools.ksp") version "2.3.14" apply false
}
