import java.util.Properties

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val runtimeProps = Properties().also { props ->
    val f = rootProject.file("runtime-version.properties")
    if (f.exists()) f.inputStream().use { props.load(it) }
}
val runtimeVersion = runtimeProps.getProperty("runtimeVersion", "1.0.0").trim()
val runtimeCode = runtimeProps.getProperty("runtimeCode", "1").trim().toInt()
val hostApiVersion = runtimeProps.getProperty("hostApi", "1").trim().toInt()

android {
    namespace = "com.studyontv.runtime"
    compileSdk = 36

    defaultConfig {
        minSdk = 21
        buildConfigField("String", "RUNTIME_VERSION", "\"$runtimeVersion\"")
        buildConfigField("int", "RUNTIME_CODE", "$runtimeCode")
        buildConfigField("int", "HOST_API_VERSION", "$hostApiVersion")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    compileOnly(project(":host-api"))
}
