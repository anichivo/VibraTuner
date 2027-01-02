package com.personal.vibratuner.data.youtube

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.personal.vibratuner.R
import com.personal.vibratuner.core.i18n.AppLocale
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.data.download.MediaStoreDownloadStore
import com.personal.vibratuner.data.download.readMediaDurationMs
import com.personal.vibratuner.data.local.datastore.dataStore
import com.personal.vibratuner.data.local.db.TrackDao
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal class AndroidYouTubeLibrary(private val context: Context, private val dao: TrackDao) : YouTubeLibrary {
    private val legacyStore by lazy {
        PlatformCompat.downloadsCollection()?.let { MediaStoreDownloadStore(context, it) }
    }
    private val store by lazy {
        PlatformCompat.downloadsCollection()?.let {
            MediaStoreDownloadStore(context, it, MediaStoreDownloadStore.YOUTUBE_PATH)
        }
    }
    private val directory get() = File(context.filesDir, "youtube")

    // Повторно используем опубликованный файл и после удаления строки из коллекции.
    override suspend fun reuse(video: YouTubeVideo, clip: Clip): Boolean = storage {
        val key = clip.fileKey(video)
        // Заголовок может измениться или совпасть у разных видео. Ищем только по ID и диапазону.
        val indexed = store?.let { public ->
            context.dataStore.data.first()[stringPreferencesKey(key)]?.let(public::findPublishedByUri)
        }
        val uri = indexed ?: legacyStore?.findPublishedByStem(key)
            ?: File(directory, key).listFiles()?.firstOrNull {
                it.isFile && it.extension != "part" && it.length() > 0
            }?.let(Uri::fromFile)
            ?: directory.listFiles()?.firstOrNull {
                it.isFile && it.nameWithoutExtension == key && it.length() > 0
            }?.let(Uri::fromFile) ?: return@storage false
        if (uri.toString() !in dao.getAllTrackUris()) insert(video, clip, uri)
        true
    }

    override suspend fun save(video: YouTubeVideo, clip: Clip, file: File) = storage {
        val key = clip.fileKey(video)
        val name = video.fileName(file.extension)
        val public = store
        if (public != null) {
            val pending = checkNotNull(public.insertNamedPending(name))
            try {
                copy(file, checkNotNull(pending.openOutput()))
                currentCoroutineContext().ensureActive()
                check(pending.publish())
                context.dataStore.edit { it[stringPreferencesKey(key)] = pending.uri.toString() }
                insert(video, clip, pending.uri)
            } catch (e: Exception) {
                pending.discard()
                throw e
            }
        } else {
            val folder = File(directory, key)
            check(folder.mkdirs() || folder.isDirectory)
            val target = File(folder, name)
            val partial = File.createTempFile("audio", ".part", folder)
            var published = false
            try {
                copy(file, partial.outputStream())
                currentCoroutineContext().ensureActive()
                check(!target.exists() && partial.renameTo(target))
                published = true
                insert(video, clip, Uri.fromFile(target))
            } catch (e: Exception) {
                if (published) target.delete() else partial.delete()
                throw e
            }
        }
    }

    private suspend fun copy(file: File, output: OutputStream) = output.use { out ->
        file.inputStream().use { input ->
            if (out is FileOutputStream) {
                val src = input.channel
                val dst = out.channel
                val size = src.size()
                var pos = 0L
                var useTransfer = size > 0L
                while (pos < size) {
                    currentCoroutineContext().ensureActive()
                    if (useTransfer) {
                        val moved = try {
                            src.transferTo(pos, minOf(2L * 1024 * 1024, size - pos), dst)
                        } catch (_: IOException) {
                            useTransfer = false
                            0L
                        }
                        if (moved > 0L) {
                            pos += moved
                            continue
                        }
                        useTransfer = false
                    }
                    src.position(pos)
                    val buffer = ByteBuffer.allocate(256 * 1024)
                    while (pos < size) {
                        currentCoroutineContext().ensureActive()
                        buffer.clear()
                        val count = src.read(buffer)
                        if (count < 0) break
                        buffer.flip()
                        while (buffer.hasRemaining()) dst.write(buffer)
                        pos += count
                    }
                    break
                }
                return@use
            }
            val buffer = ByteArray(256 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                out.write(buffer, 0, count)
            }
        }
    }

    private suspend fun insert(video: YouTubeVideo, clip: Clip, uri: Uri) {
        val duration = readMediaDurationMs("YouTube", video.id) { setDataSource(context, uri) }
        val title = if (clip.section(video.seconds) == null) video.title else AppLocale.localizedContext(context).getString(
            R.string.youtube_clip_title, video.title, youtubeTime(clip.start), youtubeTime(clip.end)
        )
        val track = TrackEntity(
            uri = uri.toString(), title = title, artist = video.artist,
            durationMs = duration.takeIf { it > 0 } ?: clip.length * 1000L,
            source = TrackSource.YOUTUBE.value
        )
        currentCoroutineContext().ensureActive()
        // После фиксации строки отмена уже не должна удалить её файл.
        withContext(NonCancellable) {
            val result = dao.insertTracks(listOf(track)).single()
            check(result != -1L || track.uri in dao.getAllTrackUris())
        }
    }

    private suspend fun <T> storage(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw StorageException(e)
    }
}
