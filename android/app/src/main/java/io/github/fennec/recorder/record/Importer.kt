package io.github.fennec.recorder.record

import android.content.ContentResolver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import io.github.fennec.recorder.data.Recording
import io.github.fennec.recorder.data.RecordingDao
import io.github.fennec.recorder.data.SyncState
import java.io.File
import java.io.InputStream
import java.util.Calendar
import java.util.UUID

/** An audio file another app shared with Fennec Recorder (a call recording, say). */
class SharedFile(
    /** Its file name, if the other app gave one. */
    val name: String?,
    val mime: String?,
    /** When the file was last written, ms since the epoch, if known. */
    val modifiedAt: Long?,
    val open: () -> InputStream?,
) {
    companion object {
        /** Reads what the content URI tells about itself; the bytes are read later. */
        fun from(resolver: ContentResolver, uri: Uri): SharedFile {
            var name: String? = null
            var modified: Long? = null
            runCatching {
                resolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }
                            ?.let { if (!c.isNull(it)) name = c.getString(it) }
                        // DocumentsProvider: ms. MediaStore: seconds.
                        c.getColumnIndex("last_modified").takeIf { it >= 0 && !c.isNull(it) }
                            ?.let { modified = c.getLong(it) }
                        if (modified == null) {
                            c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED).takeIf { it >= 0 && !c.isNull(it) }
                                ?.let { modified = c.getLong(it) * 1000 }
                        }
                    }
                }
            }
            if (name == null && uri.scheme == ContentResolver.SCHEME_FILE) name = uri.lastPathSegment
            return SharedFile(name, resolver.getType(uri), modified?.takeIf { it > 0 }) {
                resolver.openInputStream(uri)
            }
        }
    }
}

/** How importing one shared file went. */
sealed interface Imported {
    data class Added(val id: String) : Imported

    /** The same audio is already in the app. */
    data class Already(val id: String) : Imported

    data class Refused(val name: String, val message: String) : Imported
}

/**
 * Turns audio files shared from other apps into recordings, waiting to be
 * sent like any other. Android lets only system apps record phone calls,
 * but many phones' own dialers do; this is how those recordings get to
 * Fennec. The file is copied into the app, so the other app may delete
 * its own.
 */
class Importer(
    private val dao: RecordingDao,
    private val dir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val duration: (File) -> Long = ::durationOf,
) {
    suspend fun import(f: SharedFile): Imported {
        val label = f.name ?: "The shared file"
        val ext = extensionFor(f.name, f.mime)
            ?: return Imported.Refused(label, "$label is not an audio file Fennec can read.")
        val id = UUID.randomUUID().toString()
        val file = File(dir, "$id.$ext")
        dir.mkdirs()
        val copied = runCatching {
            val input = f.open() ?: return@runCatching false
            input.use { i -> file.outputStream().use { i.copyTo(it) } }
            true
        }.getOrDefault(false)
        if (!copied || file.length() == 0L) {
            file.delete()
            return Imported.Refused(label, "$label could not be read.")
        }
        val sha = Recorder.sha256(file)
        dao.withChecksum(sha)?.let {
            file.delete()
            return Imported.Already(it.id)
        }
        val r = Recording(
            id = id,
            title = titleFrom(f.name) ?: Recorder.defaultTitle(),
            recordedAt = f.name?.let(::dateInName) ?: f.modifiedAt ?: now(),
            durationMs = duration(file),
            fileName = file.name,
            ext = ext,
            size = file.length(),
            sha256 = sha,
            state = SyncState.WAITING,
        )
        dao.put(r)
        return Imported.Added(id)
    }

    companion object {
        /** What Fennec reads (`sync::inbound::EXTENSIONS` on the desktop). */
        val EXTENSIONS = setOf("m4a", "aac", "mp3", "ogg", "opus", "wav", "flac", "webm", "amr", "3gp", "3ga", "mp4")

        private val MIME = mapOf(
            "audio/mp4" to "m4a", "audio/x-m4a" to "m4a", "audio/m4a" to "m4a", "audio/mp4a-latm" to "m4a",
            "audio/aac" to "aac", "audio/aacp" to "aac", "audio/x-aac" to "aac",
            "audio/mpeg" to "mp3", "audio/mp3" to "mp3",
            "audio/ogg" to "ogg", "application/ogg" to "ogg", "audio/opus" to "opus",
            "audio/wav" to "wav", "audio/x-wav" to "wav", "audio/wave" to "wav", "audio/vnd.wave" to "wav",
            "audio/flac" to "flac", "audio/x-flac" to "flac", "audio/webm" to "webm",
            "audio/amr" to "amr", "audio/3gpp" to "3gp", "video/mp4" to "mp4",
        )

        /** The type of a copy in shared storage; MediaStore renames a file whose type does not match. */
        fun mimeFor(ext: String): String = when (ext) {
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "mp3" -> "audio/mpeg"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/x-wav"
            "flac" -> "audio/flac"
            "webm" -> "audio/webm"
            "amr" -> "audio/amr"
            "3gp", "3ga" -> "audio/3gpp"
            "mp4" -> "video/mp4"
            else -> "application/octet-stream"
        }

        /** The file name's extension when Fennec reads it, else one from the type. */
        fun extensionFor(name: String?, mime: String?): String? {
            name?.substringAfterLast('.', "")?.lowercase()?.takeIf { it in EXTENSIONS }?.let { return it }
            return mime?.lowercase()?.substringBefore(';')?.trim()?.let(MIME::get)
        }

        /** The file name without its extension, as call recorders name them ("Call with Anna"). */
        fun titleFrom(name: String?): String? {
            val base = name?.substringBeforeLast('.')?.replace('_', ' ')?.trim() ?: return null
            return base.takeIf { it.isNotBlank() }?.take(200)
        }

        private val FULL = Regex("""(?<!\d)(20\d{2})-?(\d{2})-?(\d{2})[ _T-]?(\d{2})[-.:h]?(\d{2})(?:[-.:m]?(\d{2}))?(?!\d)""")
        private val SHORT = Regex("""(?<!\d)(\d{2})(\d{2})(\d{2})[ _-](\d{2})(\d{2})(\d{2})(?!\d)""")

        /**
         * When the call was, from the file name, local time: call recorders
         * name files by when they started ("…_20261129_101530",
         * "…_261129_101530", "… 2026-11-29 10-15-30"). Null if none.
         */
        fun dateInName(name: String, now: Long = System.currentTimeMillis()): Long? {
            val m = FULL.find(name)?.groupValues?.let { g -> listOf(g[1], g[2], g[3], g[4], g[5], g[6]) }
                ?: SHORT.find(name)?.groupValues?.let { g -> listOf("20" + g[1], g[2], g[3], g[4], g[5], g[6]) }
                ?: return null
            val n = m.map { it.ifEmpty { "0" }.toInt() }
            if (n[1] !in 1..12 || n[2] !in 1..31 || n[3] > 23 || n[4] > 59 || n[5] > 59) return null
            val cal = Calendar.getInstance().apply {
                isLenient = false
                clear()
                set(n[0], n[1] - 1, n[2], n[3], n[4], n[5])
            }
            val t = runCatching { cal.timeInMillis }.getOrNull() ?: return null
            // A date in the future is some other number in the name.
            return t.takeIf { it <= now + 86_400_000L }
        }

        fun durationOf(file: File): Long = runCatching {
            val m = MediaMetadataRetriever()
            try {
                m.setDataSource(file.absolutePath)
                m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                m.release()
            }
        }.getOrDefault(0L)
    }
}
