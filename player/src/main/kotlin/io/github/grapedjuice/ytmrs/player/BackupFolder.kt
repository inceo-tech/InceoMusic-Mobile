/*
 * Copyright (C) 2026 InterTune
 *
 * SPDX-License-Identifier: GPL-3.0
 *
 * From InterTune (https://github.com/ItzSkyeYT/InterTune), changed for Aeri in December 2026.
 */

package io.github.grapedjuice.ytmrs.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDateTime

/** What is asked of Android for a picked folder. */
internal const val FOLDER_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/** Gives the folder [old] back to Android, unless backups or downloads still go in it: there is one permission for both. */
internal fun letGoOfFolder(app: Context, old: String) {
    if (old == Backups.folder(app) || old == DownloadFiles.folder(app)) return
    try {
        app.contentResolver.releasePersistableUriPermission(Uri.parse(old), FOLDER_ACCESS)
    } catch (_: SecurityException) {
    }
}

/** A folder picked in Android's own picker: the one automatic backups go in, or the one downloads are saved in. Off the main thread only. */
internal class BackupFolder(private val context: Context, private val tree: Uri) {
    private val resolver = context.contentResolver
    private val folder: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    /** The folder's own name. */
    fun name(): String? = try {
        resolver.query(folder, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    /** What to call the folder in Settings, when it has no name to ask for either. */
    fun shownName(): String? = name() ?: tree.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')

    /**
     * Saves a song of [size] bytes as [name], unless it is there: that name, or that with the number Android
     * adds for another of it, and the same size or as many bytes of [audio] (in a .m4a), whatever its
     * cover and tags are by now. What an earlier try left half written goes.
     */
    fun save(name: String, size: Long, audio: Long?, body: (OutputStream) -> Unit) {
        val files = try {
            list()
        } catch (e: Exception) {
            // A folder that can't be listed now may still take a file.
            Log.w(TAG, "the folder could not be listed: ${e.javaClass.simpleName}")
            emptyList()
        }
        val numbered = Regex(Regex.escape(name.substringBeforeLast('.')) + """( \(\d+\))?""" + Regex.escape("." + name.substringAfterLast('.')))
        for (f in files.filter { numbered.matches(it.name) }) {
            if (f.size == size) return
            val there = audio?.let { audioOf(f.uri) }?.takeIf { it.length == audio } ?: continue
            if (there.whole) return
            // Cut off, in a folder that can't rename.
            delete(f.uri)
        }
        files.filter { it.name == BackupNames.partial(name) }.forEach { delete(it.uri) }
        write(name, body) { true }
    }

    private fun audioOf(file: Uri): M4aFile.Audio? = try {
        resolver.openInputStream(file)?.use(M4aFile::audioIn)
    } catch (_: Exception) {
        null
    }

    /**
     * Writes a file called [name] with [body]. It has another name until it is whole, so that a
     * backup cut off never counts as one; one that fails is deleted. A provider that can't rename
     * gets the name at once. [fits]: whether the name it was given in the end will do.
     */
    fun write(name: String, body: (OutputStream) -> Unit, fits: (String) -> Boolean = BackupNames::isBackup) = reaching {
        var file = create(BackupNames.partial(name))
        val renames = canRename(file)
        if (!renames) {
            delete(file)
            file = create(name)
        }
        try {
            (resolver.openOutputStream(file) ?: throw IOException("no stream")).use(body)
            if (renames) {
                file = DocumentsContract.renameDocument(resolver, file, name) ?: throw IOException("could not rename")
                val now = nameOf(file)
                if (now == null || !fits(now)) throw IOException("renamed to something else")
            }
        } catch (e: Exception) {
            delete(file)
            throw e
        }
    }

    /** Deletes the automatic backups past the newest [keep], and what a backup cut off left. Never fails: the new one is safe by now. */
    fun prune(keep: Int, now: LocalDateTime) {
        val files = try {
            list()
        } catch (e: Exception) {
            Log.w(TAG, "the backup folder could not be listed: ${e.javaClass.simpleName}")
            return
        }
        val names = files.map { it.name }
        val gone = (BackupNames.toDelete(names, keep) + BackupNames.leftovers(names, now)).toSet()
        for (f in files) if (f.name in gone) delete(f.uri)
    }

    // The kind is the one no name ending is added for: ".partial" must stay the end of it.
    private fun create(name: String): Uri =
        DocumentsContract.createDocument(resolver, folder, "application/octet-stream", name) ?: throw IOException("could not create a file")

    private fun nameOf(file: Uri): String? = resolver.query(file, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    /** Asked, not tried: a provider that can't would be left with a whole backup under the wrong name. */
    private fun canRename(file: Uri): Boolean = try {
        resolver.query(file, arrayOf(Document.COLUMN_FLAGS), null, null, null)?.use { it.moveToFirst() && it.getInt(0) and Document.FLAG_SUPPORTS_RENAME != 0 } ?: false
    } catch (_: Exception) {
        false
    }

    private fun delete(file: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, file)
        } catch (e: Exception) {
            Log.w(TAG, "a file in the backup folder could not be deleted: ${e.javaClass.simpleName}")
        }
    }

    /**
     * What is in the folder. A cloud folder that is still loading, or can't be reached, says so
     * only beside its list: that list is not the folder's, and nothing is deleted by it.
     */
    private fun list(): List<Entry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cursor = resolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE), null, null, null) ?: throw IOException("no list")
        return cursor.use { c ->
            val more = c.extras
            if (more?.getBoolean(DocumentsContract.EXTRA_LOADING, false) == true || more?.getString(DocumentsContract.EXTRA_ERROR) != null) throw IOException("only part of the list")
            buildList {
                while (c.moveToNext()) add(Entry(c.getString(1) ?: continue, DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0) ?: continue), c.getLong(2)))
            }
        }
    }

    private class Entry(val name: String, val uri: Uri, val size: Long)

    /** Whatever the folder's provider throws (gone, not allowed any more, offline) is one thing here. */
    private fun reaching(block: () -> Unit) = try {
        block()
    } catch (e: BackupError) {
        throw e
    } catch (e: Exception) {
        throw BackupError(BackupProblem.Unreachable, e)
    }

    private companion object {
        const val TAG = "aeri"
    }
}
