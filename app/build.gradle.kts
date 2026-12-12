plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("kapt")
}
android {
    namespace = "dev.mate.assistant"
    compileSdk = 34
    defaultConfig {
        applicationId = "dev.mate.assistant"
        minSdk = 26
        targetSdk = 34
        versionCode = (project.findProperty("androidVersionCode") as String?)?.toIntOrNull() ?: 32
        versionName = (project.findProperty("androidVersionName") as String?)?.takeIf { it.isNotBlank() } ?: "2.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // With AGP 8.2, let Android extract native libraries on 16 KB page-size devices.
    packaging { jniLibs { useLegacyPackaging = true } }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets { getByName("androidTest").assets.srcDir("$projectDir/schemas") }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.8" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
kapt { arguments { arg("room.schemaLocation", "$projectDir/schemas") } }
dependencies {
    androidTestCompileOnly(files(
        "${android.sdkDirectory}/platforms/android-34/optional/android.test.runner.jar",
        "${android.sdkDirectory}/platforms/android-34/optional/android.test.base.jar"))
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation(project(":engine:commands"))
    implementation(project(":engine:tools"))
    testImplementation("junit:junit:4.13.2")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.compose.material3:material3:1.2.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    kapt("androidx.room:room-compiler:2.6.1")
    testImplementation("org.xerial:sqlite-jdbc:3.45.1.0")
    androidTestImplementation("androidx.room:room-testing:2.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.6.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.6.1")
}
