// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 DiscMount contributors

package dev.discmount.app

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import dev.discmount.core.export.ExportDocument
import dev.discmount.core.export.ExportStorage
import java.io.IOException
import java.util.Locale

internal class SafExportStorage(private val resolver: ContentResolver, private val tree: Uri) : ExportStorage {
    init {
        require(tree.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(tree))
    }

    override val root: String = DocumentsContract.getTreeDocumentId(tree)

    private fun document(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    override fun availableBytes(): Long? {
        val columns = arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
        val writable = resolver.query(document(root), columns, null, null, null)?.use {
            it.moveToFirst() && it.getString(0) == Document.MIME_TYPE_DIR &&
                (it.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE) != 0
        }
        if (writable != true) throw IOException("Cannot create items in the selected folder")
        if (tree.authority != "com.android.externalstorage.documents" || !root.startsWith("primary:")) return null
        return runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrNull()
    }

    override fun children(parent: String): List<ExportDocument> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)
        val cursor = resolver.query(uri, columns, null, null, null) ?: throw IOException("Cannot list destination")
        return cursor.use {
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) throw IOException("Destination is still loading")
            buildList {
                while (it.moveToNext()) {
                    add(ExportDocument(it.getString(0), it.getString(1)))
                }
            }
        }
    }

    override fun create(parent: String, name: String, directory: Boolean): String {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = if (directory) Document.MIME_TYPE_DIR else
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        val created = DocumentsContract.createDocument(resolver, document(parent), mime, name)
            ?: throw IOException("Cannot create $name")
        if (created.authority != tree.authority) throw IOException("Invalid destination document")
        return DocumentsContract.getDocumentId(created)
    }

    override fun displayName(id: String): String =
        resolver.query(document(id), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: throw IOException("Cannot read destination name")

    override fun size(file: String): Long? =
        runCatching {
            resolver.query(document(file), arrayOf(Document.COLUMN_SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { size -> size >= 0 } else null
            }
        }.getOrNull()

    override fun write(file: String) = resolver.openOutputStream(document(file), "w")
        ?: throw IOException("Cannot open destination for writing")

    override fun read(file: String) = resolver.openInputStream(document(file))
        ?: throw IOException("Cannot reopen destination for verification")

    override fun delete(file: String) = DocumentsContract.deleteDocument(resolver, document(file))
}
