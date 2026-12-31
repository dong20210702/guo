// 插件版本集中声明; 各模块只写 id, 不写 version。
plugins {
    id("com.android.application") version "9.1.1" apply false
    id("com.android.library") version "9.1.1" apply false
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.5.0" apply false
    // Apollo 4.1.1 兼容 Kotlin 2.0.x；schema 已 vendor 到 core/network/src/main/graphql，
    // 首次构建不需要 GITHUB_TOKEN、不需要联网下 schema（raw.githubusercontent 在国内不通）。
    id("com.apollographql.apollo") version "4.4.4" apply false
    id("com.google.devtools.ksp") version "2.3.16" apply false
}
