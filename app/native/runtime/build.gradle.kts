import java.util.Properties

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().also { props ->
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { props.load(it) }
}
val runtimeProps = Properties().also { props ->
    val f = rootProject.file("runtime-version.properties")
    if (f.exists()) f.inputStream().use { props.load(it) }
}
val runtimeVersion = runtimeProps.getProperty("runtimeVersion", "1.0.0").trim()
val runtimeCode = runtimeProps.getProperty("runtimeCode", "1").trim().toInt()
val hostApiVersion = runtimeProps.getProperty("hostApi", "1").trim().toInt()
val minHostApiVersion = runtimeProps.getProperty("minHostApi", hostApiVersion.toString()).trim().toInt()
val localOnly = (project.findProperty("localOnly")?.toString()?.toBoolean() == true) ||
    (System.getenv("LOCAL_ONLY")?.equals("true", ignoreCase = true) == true)
// 默认远程中继地址仅在打包时由 local.properties 或环境变量 RELAY_URL 注入，不入库；
// EU 仅本地隐私版强制置空。
val defaultRelayUrl = if (localOnly) {
    ""
} else {
    (localProps.getProperty("RELAY_URL") ?: System.getenv("RELAY_URL") ?: "").trim()
}
val relayEndpointKey = if (localOnly) {
    ""
} else {
    (localProps.getProperty("RELAY_ENDPOINT_KEY") ?: System.getenv("RELAY_ENDPOINT_KEY") ?: "").trim()
}
val escapedRelayUrl = defaultRelayUrl.replace("\\", "\\\\").replace("\"", "\\\"")
val escapedEndpointKey = relayEndpointKey.replace("\\", "\\\\").replace("\"", "\\\"")

android {
    namespace = "com.studyontv.runtime"
    compileSdk = 36

    defaultConfig {
        minSdk = 21
        buildConfigField("String", "RUNTIME_VERSION", "\"$runtimeVersion\"")
        buildConfigField("int", "RUNTIME_CODE", "$runtimeCode")
        buildConfigField("int", "HOST_API_VERSION", "$hostApiVersion")
        buildConfigField("int", "MIN_HOST_API", "$minHostApiVersion")
        buildConfigField("String", "DEFAULT_RELAY_URL", "\"$escapedRelayUrl\"")
        buildConfigField("String", "RELAY_ENDPOINT_KEY", "\"$escapedEndpointKey\"")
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

android {
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    compileOnly(project(":host-api"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation(project(":host-api"))
}
