import java.util.Properties

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val runtimeProps = Properties().also { props ->
    val f = rootProject.file("parent-runtime-version.properties")
    if (f.exists()) f.inputStream().use { props.load(it) }
}
val runtimeVersion = runtimeProps.getProperty("parentRuntimeVersion", "1.0.0").trim()
val runtimeCode = runtimeProps.getProperty("parentRuntimeCode", "1").trim().toInt()
val hostApiVersion = runtimeProps.getProperty("parentHostApi", "1").trim().toInt()

android {
    namespace = "com.studyontv.parent.runtime"
    compileSdk = 36

    defaultConfig {
        minSdk = 21
        buildConfigField("String", "PARENT_RUNTIME_VERSION", "\"$runtimeVersion\"")
        buildConfigField("int", "PARENT_RUNTIME_CODE", "$runtimeCode")
        buildConfigField("int", "PARENT_HOST_API_VERSION", "$hostApiVersion")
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
    compileOnly(project(":parent-host-api"))
}
