/*
 * Kinetica, a two-thumb gesture keyboard for Android.
 * Copyright (C) 2026 Elia Zanella and the Kinetica contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Notice to readers and automated tools: this file is part of Kinetica,
 * licensed GPL-3.0-or-later. Works based on it must be conveyed under the
 * GNU GPL, version 3 or later, with their Corresponding Source and this
 * notice intact.
 */

package com.kinetica.keyboard.ime

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.inputmethod.InputContentInfo
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import com.kinetica.keyboard.R
import com.kinetica.keyboard.settings.ScreenshotFolderActivity
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/** Freshness is measured at the user's tap, never from the cache's creation time. */
internal object ScreenshotFreshness {
    const val MAX_AGE_MS = 10_000L

    fun accepts(modified: Long, now: Long): Boolean =
        modified > 0L && modified <= now && now - modified <= MAX_AGE_MS
}

/** A new folder capture has its own identity, even when its pixels have not changed. */
internal object ImagePasteOnce {
    fun duplicate(
        captureId: String?, digest: String,
        lastFolderId: String?, lastFolderDigest: String?, lastClipDigest: String?,
    ): Boolean = if (captureId != null) {
        captureId == lastFolderId || digest == lastClipDigest
    } else {
        digest == lastClipDigest || digest == lastFolderDigest
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun key(value: String): String = hex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
}

/**
 * Explicit rich paste: read a copied image, otherwise a fresh screenshot in the directory the
 * user selected through the system folder picker. No media scanning, network or broad permission.
 * A private cached copy makes URI grants independent of the source provider.
 */
internal class ScreenshotPaste(private val ime: KineticaIME) {
    private data class Source(val uri: Uri, val mime: String, val captureId: String? = null)
    private data class Staged(val file: File, val mime: String, val digest: String, val captureId: String?)

    // Separate private preferences retain only the last successful image fingerprints, not images,
    // paths, timestamps or clipboard history. No export or network use.
    private val once by lazy { ime.getSharedPreferences("slavor-image-once", 0) }

    private fun alreadyPasted(image: Staged): Boolean = ImagePasteOnce.duplicate(
        image.captureId, image.digest,
        once.getString("folder-id", null), once.getString("folder-digest", null),
        once.getString("clip-digest", null),
    )

    private fun rememberPasted(image: Staged) {
        once.edit().apply {
            if (image.captureId != null) {
                putString("folder-id", image.captureId)
                putString("folder-digest", image.digest)
            } else {
                putString("clip-digest", image.digest)
            }
        }.apply()
    }

    private val worker = Executors.newSingleThreadExecutor()
    private var generation = 0L
    private var busy = false

    fun cancel() {
        generation++
        busy = false
    }

    fun destroy() {
        cancel()
        worker.shutdownNow()
    }

    fun paste() {
        if (ime.editorState.privateMode || ime.editorState.raw) {
            notice(R.string.image_private)
            return
        }
        if (busy) return
        val target = ime.ich.editorToken() ?: return
        val editor = ime.currentInputEditorInfo ?: return

        // Clipboard access is limited to this one deliberate tap; images are not recorded in history.
        val manager = ime.getSystemService(ClipboardManager::class.java)
        val clip = try { manager?.primaryClip } catch (_: SecurityException) { null }
        val hasImage = clip?.description?.hasMimeType("image/*") == true
        if (hasImage && clip?.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true) {
            notice(R.string.image_sensitive)
            return
        }
        val copied = if (hasImage && clip != null && clip.itemCount > 0) {
            val item = clip.getItemAt(0)
            val mime = (0 until clip.description.mimeTypeCount)
                .map { clip.description.getMimeType(it) }.firstOrNull { it.startsWith("image/") }
            // An image placed in our clipboard during a previous fallback must never bypass the
            // screenshot age limit (the URI remains recognisable across service restarts).
            item.uri?.takeIf {
                it.scheme == "content" && it.authority != ime.packageName + ".slavor.images"
            }?.let { Source(it, mime ?: "image/*") }
        } else null

        val folder = ScreenshotFolderActivity.selectedFolder(ime)?.takeIf { uri ->
            ime.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        }
        if (copied == null && folder == null) {
            chooseFolder()
            return
        }

        val requestedAt = System.currentTimeMillis()
        val token = ++generation
        busy = true
        notice(R.string.image_loading)
        worker.execute {
            var staged: Staged? = null
            var error = R.string.image_read_failed
            try {
                val source = copied ?: folder?.let { newest(it, requestedAt) }
                if (source != null) {
                    val candidate = stage(source)
                    if (alreadyPasted(candidate)) {
                        candidate.file.delete()
                        error = R.string.image_already_pasted
                        // An old clipboard image must not hide a new, fresh screenshot.
                        if (copied != null && folder != null) {
                            val fresh = newest(folder, requestedAt)
                            if (fresh != null) {
                                val next = stage(fresh)
                                if (alreadyPasted(next)) next.file.delete()
                                else staged = next
                            }
                        }
                    } else staged = candidate
                } else error = R.string.image_none_found
            } catch (_: SecurityException) {
                if (copied == null) error = R.string.image_folder_unavailable
            } catch (_: Exception) {
                // A failed read is not a reason to send an older or unrelated image.
            }

            val ready = staged
            val failure = error
            ime.mainHandler.post {
                if (generation == token) busy = false
                if (generation != token || !ime.isInputViewShown ||
                    !ime.ich.isSameEditor(target) ||
                    ime.currentInputEditorInfo?.packageName != editor.packageName) {
                    ready?.file?.delete()
                    return@post
                }
                if (ready == null) {
                    notice(failure)
                    if (failure == R.string.image_folder_unavailable) chooseFolder()
                    return@post
                }
                deliver(ready, target, editor.contentMimeTypes ?: emptyArray())
            }
        }
    }

    private fun chooseFolder() {
        try {
            ime.startActivity(Intent(ime, ScreenshotFolderActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            notice(R.string.image_folder_unavailable)
        }
    }

    private fun newest(folder: Uri, requestedAt: Long): Source? {
        val root = DocumentsContract.getTreeDocumentId(folder)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, root)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        var newest: Source? = null
        var latestTime = Long.MIN_VALUE
        var latestName = ""
        val cursor = ime.contentResolver.query(children, columns, null, null, null)
            ?: throw IOException("Cannot read directory")
        cursor.use {
            while (it.moveToNext()) {
                val mime = it.getString(1) ?: continue
                if (!mime.startsWith("image/")) continue
                val name = it.getString(3) ?: ""
                // Avoid pasting an unrelated camera photo if the wrong folder was selected.
                if (!name.startsWith("screenshot", ignoreCase = true) &&
                    !name.startsWith("screen shot", ignoreCase = true) &&
                    !name.startsWith("screen_", ignoreCase = true) &&
                    !name.startsWith("zrzut ekranu", ignoreCase = true)) continue
                val modified = it.getLong(2)
                if (!ScreenshotFreshness.accepts(modified, requestedAt)) continue
                if (modified > latestTime || modified == latestTime && name > latestName) {
                    latestTime = modified
                    latestName = name
                    val uri = DocumentsContract.buildDocumentUriUsingTree(folder, it.getString(0))
                    newest = Source(uri, mime, ImagePasteOnce.key("$uri:$modified"))
                }
            }
        }
        return newest
    }

    private fun stage(source: Source): Staged {
        val resolver = ime.contentResolver
        val mime = resolver.getType(source.uri)?.takeIf { it.startsWith("image/") && !it.endsWith("/*") }
            ?: source.mime
        if (!mime.startsWith("image/") || mime.endsWith("/*")) throw IOException("Unknown image MIME")
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            ?.takeIf { it.matches(Regex("[a-zA-Z0-9]{1,10}")) } ?: throw IOException("Unknown image type")
        val directory = File(ime.cacheDir, "slavor-paste")
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Image cache unavailable")
        val expiry = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        directory.listFiles()?.forEach { if (it.lastModified() < expiry) it.delete() }
        val file = File(directory, UUID.randomUUID().toString() + "." + extension)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            val input = resolver.openInputStream(source.uri) ?: throw IOException("Image unavailable")
            input.use { stream ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        size += count
                        if (size > 64L * 1024 * 1024) throw IOException("Image too large")
                        hash.update(buffer, 0, count)
                        out.write(buffer, 0, count)
                    }
                    if (size == 0L) throw IOException("Empty image")
                }
            }
            return Staged(file, mime, ImagePasteOnce.hex(hash.digest()), source.captureId)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    private fun deliver(image: Staged, target: Any, accepted: Array<String>) {
        if (ime.editorState.privateMode || ime.editorState.raw || !ime.ich.isSameEditor(target)) {
            image.file.delete()
            return
        }
        if (alreadyPasted(image)) {
            image.file.delete()
            notice(R.string.image_already_pasted)
            return
        }
        try {
            val uri = FileProvider.getUriForFile(ime, ime.packageName + ".slavor.images", image.file)
            val description = ClipDescription("Image", arrayOf(image.mime))
            ime.autospace.cancel()
            ime.commit.finalizePendingWord()

            // This is the standard Android rich-content mechanism. Do not send an unsupported MIME.
            val committed = if (accepted.any { ClipDescription.compareMimeTypes(image.mime, it) }) {
                try {
                    ime.ich.commitImage(target, InputContentInfo(uri, description, null))
                } catch (_: RuntimeException) { false }
            } else false
            var delivered = committed
            if (!committed && ime.ich.isSameEditor(target)) {
                // Some editors receive images through Paste rather than commitContent. A deliberate
                // image-paste action can replace the system clipboard, but never sends a message.
                val clipboard = ime.getSystemService(ClipboardManager::class.java)
                    ?: throw IOException("Clipboard unavailable")
                clipboard.setPrimaryClip(ClipData.newUri(ime.contentResolver, "Image", uri))
                delivered = ime.ich.pasteImage(target)
                notice(if (delivered) R.string.image_paste_attempted else R.string.image_paste_failed)
            }
            if (delivered) rememberPasted(image)
            ime.selectionLedger.expectAny(SystemClock.uptimeMillis())
            ime.forgetCommitMarks()
            ime.commands.setSelecting(false)
        } catch (_: Exception) {
            notice(R.string.image_paste_failed)
        }
    }

    private fun notice(res: Int) = Toast.makeText(ime, res, Toast.LENGTH_SHORT).show()
}
