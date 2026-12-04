package com.lanchat.app.server

import android.content.res.AssetManager
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** 网页静态资源的来源（Android 上来自 APK assets/web；JVM 测试时可来自 classpath） */
interface WebAssets {
    fun exists(path: String): Boolean
    fun open(path: String): InputStream?
}

/** 从 Android assets/web 目录读取 */
class AndroidWebAssets(private val assetManager: AssetManager) : WebAssets {
    override fun exists(path: String): Boolean = try {
        assetManager.open("$WEB_PREFIX$path").use { true }
    } catch (_: FileNotFoundException) {
        false
    } catch (_: IOException) {
        false
    }

    override fun open(path: String): InputStream? = try {
        assetManager.open("$WEB_PREFIX$path")
    } catch (_: IOException) {
        null
    }

    companion object {
        const val WEB_PREFIX = "web/"
    }
}

/** 从 JVM classpath 读取（单元测试使用） */
class ClassPathWebAssets(private val classLoader: ClassLoader = ClassPathWebAssets::class.java.classLoader!!) : WebAssets {
    override fun exists(path: String): Boolean = open(path) != null

    override fun open(path: String): InputStream? = classLoader.getResourceAsStream("${AndroidWebAssets.WEB_PREFIX}$path")
}
