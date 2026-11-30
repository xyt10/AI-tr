package com.example.yisheng

import android.app.Application

class YishengApp : Application() {
    /** 第一次用到时才创建：前台服务被系统单独拉起时不需要它。 */
    val model: AppModel by lazy { AppModel(this) }
}
