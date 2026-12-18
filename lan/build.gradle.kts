plugins { alias(libs.plugins.android.library) }

android {
    namespace = "dev.cameramatch.lan"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":transport"))
    implementation(libs.zxing)
    implementation(libs.bouncycastle)
    testImplementation(libs.junit)
}
