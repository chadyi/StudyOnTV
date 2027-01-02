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
    val f = rootProject.file("parent-runtime-version.properties")
    if (f.exists()) f.inputStream().use { props.load(it) }
}
val runtimeVersion = runtimeProps.getProperty("parentRuntimeVersion", "1.0.0").trim()
val runtimeCode = runtimeProps.getProperty("parentRuntimeCode", "1").trim().toInt()
val hostApiVersion = runtimeProps.getProperty("parentHostApi", "1").trim().toInt()
val minHostApiVersion = runtimeProps.getProperty("minParentHostApi", hostApiVersion.toString()).trim().toInt()
val localOnly = (project.findProperty("localOnly")?.toString()?.toBoolean() == true) ||
    (System.getenv("LOCAL_ONLY")?.equals("true", ignoreCase = true) == true)
// 官方中继端点仅在私有打包期经 RELAY_OVERLAY_DIR 注入 AES-GCM 密文源码，不入公开仓库；
// 自建中继可通过 RELAY_URL 注入单地址；开源默认构建与 EU 仅本地隐私版强制生成空桩。
val relayOverlayDir = if (localOnly) {
    ""
} else {
    (localProps.getProperty("RELAY_OVERLAY_DIR") ?: System.getenv("RELAY_OVERLAY_DIR") ?: "").trim()
}
val defaultRelayUrl = if (localOnly) {
    ""
} else {
    (localProps.getProperty("RELAY_URL") ?: System.getenv("RELAY_URL") ?: "").trim()
}
val generatedRelayDir = layout.buildDirectory.dir("generated/source/relayEndpoint/kotlin")

val generateBuiltinRelayEndpoint by tasks.registering {
    val outDir = generatedRelayDir
    val isLocalOnly = localOnly
    val overlayDir = relayOverlayDir
    val fallbackUrl = defaultRelayUrl
    inputs.property("localOnly", isLocalOnly)
    inputs.property("fallbackUrl", fallbackUrl)
    if (!isLocalOnly && overlayDir.isNotEmpty()) {
        val overlayFile = file("$overlayDir/parent-runtime/com/studyontv/parent/runtime/BuiltinParentRelayEndpoint.kt")
        if (!overlayFile.isFile) {
            throw GradleException("RELAY_OVERLAY_DIR 缺少加密端点文件: ${overlayFile.absolutePath}")
        }
        inputs.file(overlayFile)
    }
    outputs.dir(outDir)
    doLast {
        val target = outDir.get().file("com/studyontv/parent/runtime/BuiltinParentRelayEndpoint.kt").asFile
        target.parentFile.mkdirs()
        val source = when {
            isLocalOnly ->
                "package com.studyontv.parent.runtime\n\ninternal object BuiltinParentRelayEndpoint {\n    fun payloadJson(): String = \"\"\n}\n"
            overlayDir.isNotEmpty() ->
                file("$overlayDir/parent-runtime/com/studyontv/parent/runtime/BuiltinParentRelayEndpoint.kt").readText(Charsets.UTF_8)
            fallbackUrl.isNotEmpty() -> {
                val safe = fallbackUrl
                    .replace("\r", "")
                    .replace("\n", "")
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("$", "\\$")
                "package com.studyontv.parent.runtime\n\ninternal object BuiltinParentRelayEndpoint {\n    fun payloadJson(): String = \"{\\\"v\\\":1,\\\"relayUrl\\\":\\\"$safe\\\"}\"\n}\n"
            }
            else ->
                "package com.studyontv.parent.runtime\n\ninternal object BuiltinParentRelayEndpoint {\n    fun payloadJson(): String = \"\"\n}\n"
        }
        if (!target.isFile || target.readText(Charsets.UTF_8) != source) {
            target.writeText(source, Charsets.UTF_8)
        }
    }
}

android {
    namespace = "com.studyontv.parent.runtime"
    compileSdk = 36

    defaultConfig {
        minSdk = 21
        buildConfigField("String", "PARENT_RUNTIME_VERSION", "\"$runtimeVersion\"")
        buildConfigField("int", "PARENT_RUNTIME_CODE", "$runtimeCode")
        buildConfigField("int", "PARENT_HOST_API_VERSION", "$hostApiVersion")
        buildConfigField("int", "MIN_PARENT_HOST_API", "$minHostApiVersion")
    }

    sourceSets["main"].kotlin.srcDir(generatedRelayDir)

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

tasks.matching { it.name == "preBuild" || (it.name.startsWith("compile") && it.name.endsWith("Kotlin")) }.configureEach {
    dependsOn(generateBuiltinRelayEndpoint)
}

dependencies {
    compileOnly(project(":parent-host-api"))
}
