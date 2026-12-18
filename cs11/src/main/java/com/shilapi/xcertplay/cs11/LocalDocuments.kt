package com.shilapi.xcertplay.cs11

import android.content.Context
import android.net.Uri
import java.io.File

/** KitKat head units without DocumentsUI. Keep exchanges inside one app-specific folder. */
internal class LocalDocuments(context: Context) {
    val directory = File(requireNotNull(context.getExternalFilesDir(null)), "HuaPlay").apply {
        check(isDirectory || mkdirs())
    }.canonicalFile

    fun choices(code: Int): List<File> {
        require(code == IMPORT || code == ICON)
        return directory.listFiles().orEmpty().filter { file ->
            val suitable = if (code == IMPORT) file.extension.equals("json", true) && file.length() in 1..32768
            else file.extension.lowercase() in listOf("png", "jpg", "jpeg", "webp") && file.length() in 1..8388608
            suitable && file.isFile && !file.isHidden && file.canonicalFile == file
        }.sortedBy { it.name.lowercase() }
    }

    fun input(code: Int, file: File): Uri {
        require(file in choices(code))
        return Uri.fromFile(file)
    }

    fun save(code: Int, body: String): File {
        require(code == EXPORT || code == REPORT)
        val suffix = if (code == REPORT) ".txt" else ".json"
        val file = File.createTempFile("HuaPlay-", suffix, directory)
        try {
            file.writeText(body)
            return file
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }
}
