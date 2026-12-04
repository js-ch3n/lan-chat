package com.lanchat.app.server

import java.io.File
import java.security.SecureRandom

/**
 * 聊天图片存储。
 *
 * 安全约束：
 * - 只接受由文件头魔数识别出的位图（PNG / JPEG / GIF / WebP），SVG 与 HTML 一律拒绝，
 *   避免把可执行内容当作图片回传给浏览器；
 * - 文件名由随机字节生成且不可预测（相当于能力令牌），因此 `/media/<name>` 无需再校验 token，
 *   浏览器才能直接用 `<img src>` 加载；
 * - 访问时只接受严格的文件名格式，并强制文件位于存储目录内，杜绝目录穿越。
 */
class MediaStore(private val dir: File, private val maxFiles: Int = MAX_FILES) {

    private val random = SecureRandom()

    /** 识别并保存一张图片，返回可公开访问的 URL；格式不受支持时返回 null */
    fun save(bytes: ByteArray): StoredMedia? {
        val kind = sniff(bytes) ?: return null
        ensureDir()
        val name = randomName() + "." + kind.ext
        val file = File(dir, name)
        file.writeBytes(bytes)
        trim()
        return StoredMedia(url = MEDIA_PREFIX + name, size = bytes.size.toLong(), contentType = kind.contentType)
    }

    /** 把消息里携带的图片 URL 规范化为 `/media/<随机名>.<ext>`；不存在或格式非法返回 null */
    fun normalizeUrl(raw: String?): String? {
        val url = raw?.trim() ?: return null
        if (!url.startsWith(MEDIA_PREFIX)) return null
        val name = url.substring(MEDIA_PREFIX.length)
        return if (fileFor(name) != null) MEDIA_PREFIX + name else null
    }

    /** 按文件名取文件；文件名非法或文件不存在时返回 null */
    fun fileFor(name: String): File? {
        if (!NAME_PATTERN.matches(name)) return null
        val file = File(dir, name)
        if (!file.isFile) return null
        // 双保险：规范化后必须仍在存储目录内（NAME_PATTERN 已排除分隔符与 ..）
        return runCatching { file.canonicalFile }.getOrNull()
            ?.takeIf { it.parentFile?.canonicalFile == dir.canonicalFile }
    }

    fun exists(name: String): Boolean = fileFor(name) != null

    fun totalFiles(): Int = dir.listFiles()?.count { it.isFile } ?: 0

    private fun ensureDir() {
        if (!dir.exists()) dir.mkdirs()
    }

    /** 控制占用的磁盘空间：文件数超过上限时删除最旧的若干张 */
    private fun trim() {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { runCatching { it.delete() } }
    }

    private fun randomName(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** 通过文件头魔数判断真实格式（不信任 Content-Type 与扩展名） */
    private fun sniff(bytes: ByteArray): ImageKind? {
        fun at(i: Int): Int = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 &&
                at(4) == 0x0D && at(5) == 0x0A && at(6) == 0x1A && at(7) == 0x0A -> ImageKind.PNG
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> ImageKind.JPEG
            at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x38 -> ImageKind.GIF
            at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
                at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50 -> ImageKind.WEBP
            else -> null
        }
    }

    enum class ImageKind(val ext: String, val contentType: String) {
        PNG("png", "image/png"),
        JPEG("jpg", "image/jpeg"),
        GIF("gif", "image/gif"),
        WEBP("webp", "image/webp"),
    }

    data class StoredMedia(val url: String, val size: Long, val contentType: String)

    companion object {
        /** 浏览器访问路径前缀（与 [StoredMedia.url] 一致） */
        const val MEDIA_PREFIX = "/media/"

        /** 单张图片最大字节数：客户端会先压缩，这里只做兜底 */
        const val MAX_BYTES = 8L * 1024 * 1024

        /** 最多保留的图片数量，超出后删除最旧的文件 */
        const val MAX_FILES = 4000

        private val NAME_PATTERN = Regex("^[0-9a-f]{32}\\.(png|jpg|gif|webp)$")

        fun contentTypeOf(name: String): String = when (name.substringAfterLast('.', "")) {
            "png" -> "image/png"
            "jpg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            else -> "application/octet-stream"
        }
    }
}
