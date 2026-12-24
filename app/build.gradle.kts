import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val espeakAndroid = rootProject.file("third_party/espeak-ng/android")
val espeakGeneratedData = espeakAndroid.resolve("build/generated/espeak-ng-data")
val espeakGeneratedRes = layout.buildDirectory.dir("generated/espeak/res")

android {
    namespace = "com.reecedunn.espeak"
    compileSdk = 36
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "com.kavibalan.tamilaccesslibrary"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        externalNativeBuild {
            cmake {
                arguments += listOf("-DUSE_ASYNC:BOOL=OFF", "-DUSE_MBROLA:BOOL=OFF", "-DUSE_LIBSONIC:BOOL=ON")
                targets += listOf("ttsespeak", "espeak-data")
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("../third_party/espeak-ng/android/jni/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    sourceSets {
        getByName("main") {
            java.srcDir("../third_party/espeak-ng/android/src")
            res.srcDir("../third_party/espeak-ng/android/res")
            res.srcDir(espeakGeneratedRes)
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

tasks.register<Zip>("packageEspeakVoiceData") {
    dependsOn("externalNativeBuildDebug")
    from(espeakGeneratedData) { into("espeak-ng-data") }
    archiveFileName.set("espeakdata.zip")
    destinationDirectory.set(espeakGeneratedRes.map { it.dir("raw") })
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
tasks.register("writeEspeakVoiceDataVersion") {
    dependsOn("packageEspeakVoiceData")
    doLast {
        val archive = espeakGeneratedRes.get().file("raw/espeakdata.zip").asFile
        val digest = MessageDigest.getInstance("SHA-256").digest(archive.readBytes())
            .joinToString("") { "%02x".format(it) }
        val versionFile = espeakGeneratedRes.get().file("raw/espeakdata_version").asFile
        versionFile.parentFile.mkdirs()
        versionFile.writeText(digest)
    }
}

val espeakResourceTasks = setOf(
    "mapDebugSourceSetPaths",
    "generateDebugResources",
    "processDebugNavigationResources",
    "mergeDebugResources",
    "packageDebugResources"
)
tasks.configureEach {
    when {
        name == "assembleDebug" ->
            dependsOn("writeEspeakVoiceDataVersion")
        name in espeakResourceTasks ->
            dependsOn("writeEspeakVoiceDataVersion", "packageEspeakVoiceData")
    }
}

