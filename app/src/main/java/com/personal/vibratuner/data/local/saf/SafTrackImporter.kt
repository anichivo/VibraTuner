package com.personal.vibratuner.data.local.saf

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.net.toUri
import com.personal.vibratuner.core.i18n.AppLocale
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackUriNormalizer

object SafTrackImporter {
    private const val TAG = "SafTrackImporter"

    private val SUPPORTED_EXTENSIONS = setOf(
        "mp3", "m4a", "wav", "ogg", "flac", "aac", "opus"
    )

    /**
     * Забирает persistable-доступ на чтение URI (папку или файл) и проверяет,
     * что он действительно сохранён. Возвращает `false`, если система отказала:
     * тогда URI запоминать для автосканирования нельзя (после перезапуска
     * доступа уже не будет).
     */
    fun takePersistablePermission(context: Context, uri: Uri): Boolean {
        return persistReadAccess(context, uri) && hasPersistedReadPermission(context, uri)
    }

    /** Для отдельных файлов не перечитываем весь список грантов на каждый URI. */
    fun persistReadAccess(context: Context, uri: Uri): Boolean {
        return try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось сохранить persistable URI разрешение для $uri", e)
            false
        }
    }

    /** Сохранён ли у приложения persistable-доступ на чтение [uri]. */
    fun hasPersistedReadPermission(context: Context, uri: Uri): Boolean = try {
        checkPersistedReadPermission(context, uri)
    } catch (e: Exception) {
        Log.w(TAG, "Не удалось проверить persistable URI разрешения: ${e.message}")
        false
    }

    /**
     * Проверка persistable-доступа с пробросом системных ошибок (нужна [FolderImportSync],
     * чтобы отличать временный сбой ContentResolver от реального отзыва доступа).
     */
    internal fun checkPersistedReadPermission(context: Context, uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == uri && permission.isReadPermission
        }

    /** Открываем файл лишь после общей проверки дублей в TrackImportInserter. */
    fun readMetadata(context: Context, candidate: TrackEntity): TrackEntity? {
        val uri = candidate.uri.toUri()
        return try {
            val fallbackTitle = AppLocale.localizedContext(context)
                .getString(com.personal.vibratuner.R.string.track_unknown_title)
            val fileName = candidate.title.takeIf { it.isNotBlank() }
                ?: queryDisplayName(context, uri) ?: uri.lastPathSegment ?: fallbackTitle
            var title = fileName.substringBeforeLast('.').ifBlank { fileName.ifBlank { fallbackTitle } }
            var artist = ""
            var durationMs = 0L

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val metaTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                val metaArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                val metaDuration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)

                if (!metaTitle.isNullOrBlank()) {
                    title = metaTitle
                }
                if (!metaArtist.isNullOrBlank()) {
                    artist = metaArtist
                }
                if (!metaDuration.isNullOrBlank()) {
                    durationMs = metaDuration.toLongOrNull() ?: 0L
                }
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось извлечь метаданные через MediaMetadataRetriever для $uri, используется имя файла", e)
            } finally {
                try {
                    retriever.release()
                } catch (e: Exception) {
                    // Игнорируем
                }
            }

            TrackEntity(
                uri = TrackUriNormalizer.normalize(uri.toString()),
                title = title,
                artist = artist,
                durationMs = durationMs,
                dateAdded = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка чтения аудиофайла $uri: ${e.message}", e)
            null
        }
    }

    /**
     * Рекурсивное сканирование дерева SAF.
     *
     * [takePermission] = false используется автосканированием сохранённой папки:
     * доступ уже проверен по `persistedUriPermissions`, а повторно «забирать»
     * грант при каждом возврате в приложение не нужно.
     */
    fun scanFolderRecursively(
        context: Context,
        treeUri: Uri,
        takePermission: Boolean = true
    ): List<TrackEntity> {
        val results = mutableListOf<TrackEntity>()
        if (takePermission) {
            takePersistablePermission(context, treeUri)
        }

        // Сохраняем прежний порядок обхода в глубину. Курсор закрывается до
        // перехода в подкаталог, включая деревья с циклическими ссылками.
        val root = DocumentsContract.getTreeDocumentId(treeUri)
        val pending = ArrayDeque<Child>()
        val visited = HashSet<String>()
        pending.addLast(Child(root, "", Document.MIME_TYPE_DIR))
        while (pending.isNotEmpty()) {
            val child = pending.removeLast()
            if (child.mime == Document.MIME_TYPE_DIR) {
                if (!visited.add(child.id)) continue
                try {
                    val children = queryChildren(context, treeUri, child.id)
                    for (i in children.indices.reversed()) pending.addLast(children[i])
                } catch (e: SecurityException) {
                    if (child.id == root) throw e
                    Log.w(TAG, "Нет доступа к подпапке ${child.id}", e)
                } catch (e: Exception) {
                    if (child.id == root) throw e
                    Log.w(TAG, "Не удалось открыть подпапку ${child.id}", e)
                }
            } else if (child.mime.startsWith("audio/", ignoreCase = true) ||
                child.name.substringAfterLast('.', "").lowercase() in SUPPORTED_EXTENSIONS
            ) {
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.id)
                results.add(TrackEntity(uri = uri.toString(), title = child.name))
            }
        }
        return results
    }

    private data class Child(val id: String, val name: String, val mime: String)

    // Один запрос на каталог вместо нескольких обращений к провайдеру на файл.
    private fun queryChildren(context: Context, tree: Uri, parent: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val resolver = context.contentResolver
        val cursor = try {
            resolver.query(uri, columns, null, null, null)
        } catch (e: IllegalArgumentException) {
            // Некоторые провайдеры работают только со стандартной проекцией.
            Log.w(TAG, "Провайдер отклонил список колонок", e)
            null
        } ?: resolver.query(uri, null, null, null, null)
            ?: throw java.io.IOException("Провайдер не вернул содержимое папки")
        return cursor.use {
            val id = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val name = it.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
            val mime = it.getColumnIndex(Document.COLUMN_MIME_TYPE)
            buildList {
                while (it.moveToNext()) {
                    val childId = it.getString(id) ?: continue
                    val displayName = if (name >= 0) it.getString(name) else null
                    val type = if (mime >= 0) it.getString(mime) else null
                    if (displayName != null && type != null) {
                        add(Child(childId, displayName, type))
                    } else {
                        val document = DocumentsContract.buildDocumentUriUsingTree(tree, childId)
                        val fallbackType = type ?: try {
                            resolver.getType(document)
                        } catch (e: RuntimeException) {
                            Log.w(TAG, "Не удалось определить тип документа", e)
                            null
                        }
                        val title = displayName ?: queryDisplayName(context, document)
                        add(Child(childId, title.orEmpty(), fallbackType.orEmpty()))
                    }
                }
            }
        }
    }

    fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        return cursor.getString(nameIndex)
                    }
                }
                null
            }
        } catch (e: Exception) {
            null
        }
    }
}
