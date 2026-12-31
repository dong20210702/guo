import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// ---- 发布签名（密钥/密码不进仓库）----
// 源码要推到公开仓库 (dong20210702/guo)，gradle.properties 里绝不能留明文密码。
// 按优先级取：本地 signing.properties（gitignore）→ 环境变量 → findProperty（-P 传入）。
// 都不给时密码为空，release 构建会签名失败而不是静默出无签名包。
val signingFile = rootProject.file("signing.properties")
val signingProps = Properties().apply {
    if (signingFile.exists()) signingFile.inputStream().use { load(it) }
}
fun signingValue(key: String): String =
    signingProps.getProperty(key)?.takeIf { it.isNotBlank() }
        ?: System.getenv(key)?.takeIf { it.isNotBlank() }
        ?: (project.findProperty(key) as? String)?.takeIf { it.isNotBlank() }
        ?: ""

android {
    namespace = "io.sourceradar.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.sourceradar.repo_watch"
        minSdk = 26
        targetSdk = 35
        versionCode = 35
        versionName = "1.0.25"
        // Step 1 只出 arm64-v8a；与既有主工程保持一致，包体/兼容性可控。
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // 正式签名：密码走上面的 signingValue()，密钥库 app/sourceradar-release.jks 已在 .gitignore。
    signingConfigs {
        create("release") {
            storeFile = file("sourceradar-release.jks")
            storePassword = signingValue("SR_STORE_PASSWORD")
            keyAlias = "sourceradar"
            keyPassword = signingValue("SR_KEY_PASSWORD")
        }
    }

    buildTypes {
        debug   { isMinifyEnabled = false }
        release {
            // 与 Media Vault 同款 R8 全套：代码混淆 + 资源裁剪。
            isMinifyEnabled = true
            isShrinkResources = true
            // AGP 8.3 起 vcsInfo 按 buildType 配。开着会把 commit SHA 写进
            // META-INF/version-control-info.textproto，属于可反查仓库的溯源线索。
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/DEPENDENCIES",
            // vcsInfo 已关，这里再挡一层，防止以后换 AGP 版本又冒出来
            "META-INF/version-control-info.textproto",
            // Kotlin 增量编译元数据，运行时不读；三方库常带一堆同名文件
            "META-INF/*.kotlin_module",
            "kotlin/**",
            // 只被 debugger 用的协程探针，release 里没人读
            "DebugProbesKt.bin",
        )
    }
}

// Kotlin 2.5 起旧 kotlinOptions 已移除，统一用顶层 compilerOptions。
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:network"))
    implementation(project(":core:data"))
    implementation(project(":feature:list"))
    implementation(project(":feature:detail"))
    implementation(project(":feature:settings"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.extended)
    implementation(libs.miuix.ui)
    implementation(libs.compose.ui.tooling.preview)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    debugImplementation("androidx.compose.ui:ui-tooling")
}

// ---- R8 映射表归档 ----
// 开启混淆后线上堆栈全是 `a.a.a(SourceFile:1)`，没有 mapping.txt 就没法还原。
// build/ 一 clean 就没了，所以每次 assembleRelease 自动另存到 mapping/<版本>/。
// mapping.txt 逐行记录「混淆名 → 原类名/方法名」，属于机密：只在本地，
// .gitignore 已排除 /mapping/，绝不进仓库或产物包。
// 还原：retrace mapping.txt crash.txt（SDK cmdline-tools 里）
val archiveMapping by tasks.registering(Copy::class) {
    from(layout.buildDirectory.dir("outputs/mapping/release"))
    // 版本号唯一出口是上面的 android.defaultConfig，别再从 gradle.properties 找
    // （SourceRadar 的版本写在 build.gradle.kts 里，findProperty 只会拿到 null）
    into(rootProject.layout.projectDirectory.dir("mapping/${android.defaultConfig.versionName}"))
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    finalizedBy(archiveMapping)
}
