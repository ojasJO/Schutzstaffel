plugins { alias(libs.plugins.android.library) }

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
        val ncnnDir = (project.findProperty("ncnnAndroidDir") as String?) ?: System.getenv("NCNN_ANDROID_DIR")
        if (!ncnnDir.isNullOrBlank()) {
            externalNativeBuild {
                cmake {
                    arguments += "-DNCNN_ANDROID_DIR=$ncnnDir"
                }
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":camera"))
    implementation(libs.litert)
    implementation(libs.litert.gpu)
    testImplementation(libs.junit)
}
