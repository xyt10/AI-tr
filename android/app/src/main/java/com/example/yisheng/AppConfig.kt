package com.example.yisheng

/** 编译期注入的配置，值来自 app/build.gradle.kts。 */
object AppConfig {
    /** 所有构建使用同一个编译期后端地址。 */
    val defaultServerUrl: String = BuildConfig.API_BASE_URL

    const val allowsCustomServer = false

    val versionText: String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
}
