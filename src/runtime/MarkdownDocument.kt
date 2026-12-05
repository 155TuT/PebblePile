package com.pebblepile.android

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException

internal fun writeMarkdownFile(resolver: ContentResolver, uri: Uri, markdown: String) {
    val file = resolver.openOutputStream(uri, "wt") ?: throw IOException("无法写入所选文件")
    file.use { it.write(markdown.toByteArray(Charsets.UTF_8)) }
}
