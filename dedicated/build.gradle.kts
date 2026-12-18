plugins {
    application
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        freeCompilerArgs.add("-Xjdk-release=11")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

application {
    mainClass.set("dev.cameramatch.dedicated.MainKt")
}

dependencies {
    implementation(project(":game-core"))
    implementation(project(":transport"))
    testImplementation(project(":authority"))
    testImplementation(project(":protocol"))
    testImplementation(libs.junit)
}
