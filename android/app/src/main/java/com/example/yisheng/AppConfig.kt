package com.example.yisheng

/** 编译期注入的配置，值来自 app/build.gradle.kts。 */
object AppConfig {
    /** 后端地址，编译时写死。调试版指向运行模拟器的电脑，正式版指向你部署的服务器。 */
    val defaultServerUrl: String = BuildConfig.API_BASE_URL

    /**
     * 是否允许在 App 里改后端地址。只有调试版允许（真机调试时要指向电脑的局域网地址）；
     * 正式版固定用编译时的地址：否则别人可以诱导用户把地址改成假服务器，骗走账号密码。
     */
    val allowsCustomServer: Boolean = BuildConfig.DEBUG

    val versionText: String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
}
