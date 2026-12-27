plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.serialization)
}

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    api(libs.coroutines)
    api(libs.serialization)
    testImplementation(libs.junit)
}

tasks.test {
    // The real servers belong to volunteers, so they are only used when asked for: -Plive
    systemProperty("live", project.hasProperty("live"))
    systemProperty("vpnca", project.findProperty("vpnca") ?: "")
    testLogging { showStandardStreams = project.hasProperty("live") }
}
