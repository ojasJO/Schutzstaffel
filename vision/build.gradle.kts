import java.security.MessageDigest

plugins { alias(libs.plugins.android.library) }

val ncnnPackage = configurations.create("ncnnPackage")
val ncnnFolder = layout.buildDirectory.dir("ncnn")
val unpackNcnn = tasks.register<Sync>("unpackNcnn") {
    val archive: FileCollection = ncnnPackage
    from({ zipTree(archive.singleFile) }) {
        include("*/arm64-v8a/**", "*/armeabi-v7a/**", "*/x86_64/**")
        eachFile { path = path.substringAfter('/') }
        includeEmptyDirs = false
    }
    into(ncnnFolder)
    doFirst {
        val digest = MessageDigest.getInstance("SHA-256").digest(archive.singleFile.readBytes())
        check(digest.joinToString("") { "%02x".format(it) } ==
            "62a9edb493ceb42a5c9cbf2d3a79b3f44bff06c625134ffb64d183dcc42c25fc") { "NCNN package checksum mismatch" }
    }
}
tasks.configureEach { if (name.startsWith("configureCMake")) dependsOn(unpackNcnn) }

android {
    namespace = "dev.cameramatch.vision"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DNCNN_ROOT=${ncnnFolder.get().asFile.invariantSeparatorsPath}" } }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":camera"))
    ncnnPackage(variantOf(libs.ncnn) { artifactType("zip") })
    testImplementation(libs.junit)
}
