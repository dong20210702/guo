plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.apollo)
}

android {
    namespace = "io.sourceradar.core.network"
    compileSdk = 37

    defaultConfig { minSdk = 26 }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Apollo：用本地 vendor 的 schema，构建期不需要 GITHUB_TOKEN、不需要联网下 schema。
// raw.githubusercontent.com 在国内不通，schema 从 jsdelivr 拉一次后固化进仓库。
apollo {
    service("github") {
        packageName.set("io.sourceradar.core.network.generated")
        // GitHub 的 DateTime 是 ISO-8601 字符串；映射成 String 省去 Any? 强转
        mapScalar("DateTime", "kotlin.String")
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
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.apollo.runtime)
    implementation(libs.apollo.api)
    implementation(libs.datastore.preferences)
}
