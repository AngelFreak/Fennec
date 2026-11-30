package io.github.fennec.recorder

import androidx.test.core.app.ApplicationProvider
import io.github.fennec.recorder.data.SyncState
import io.github.fennec.recorder.record.Imported
import io.github.fennec.recorder.record.Importer
import io.github.fennec.recorder.record.SharedFile
import io.github.fennec.recorder.record.Recorder
import io.github.fennec.recorder.ui.importNotice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
class ImportTest {
    private val copies = FakeCopies()
    private lateinit var app: AppGraph

    @Before
    fun setUp() {
        app = FennecApp.build(ApplicationProvider.getApplicationContext(), inMemory = true, copies = copies)
    }

    private fun shared(name: String?, bytes: ByteArray = ByteArray(64) { it.toByte() }, mime: String? = null, modified: Long? = null) =
        SharedFile(name, mime, modified) { bytes.inputStream() }

    private fun local(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int) =
        Calendar.getInstance().apply { clear(); set(y, mo - 1, d, h, mi, s) }.timeInMillis

    @Test
    fun `a shared call recording waits to be sent, with its own type`() = runBlocking {
        val result = app.importShared(listOf(shared("Call recording Anna_261128_143005.m4a")))
        val id = (result.single() as Imported.Added).id
        val r = app.db.recordings().get(id)!!
        assertEquals(SyncState.WAITING, r.state)
        assertEquals("m4a", r.ext)
        assertEquals("$id.m4a", r.fileName)
        assertEquals("Call recording Anna 261128 143005", r.title)
        assertEquals(local(2026, 11, 28, 14, 30, 5), r.recordedAt)
        val file = File(app.dir, r.fileName)
        assertEquals(64L, r.size)
        assertEquals(Recorder.sha256(file), r.sha256)
        assertEquals(listOf(r), app.db.recordings().toSend())
        assertNotNull("it gets a copy for USB transfer", r.usbAudio)
        assertTrue(copies.files.values.contains("$id.m4a"))
    }

    @Test
    fun `the same file twice is one recording`() = runBlocking {
        val first = app.importShared(listOf(shared("a.mp3"))).single() as Imported.Added
        val again = app.importShared(listOf(shared("copy of a.mp3"))).single()
        assertEquals(Imported.Already(first.id), again)
        assertEquals(1, app.db.recordings().toSend().size)
        assertEquals(1, app.dir.listFiles()!!.size)
    }

    @Test
    fun `files Fennec cannot read are refused and leave nothing behind`() = runBlocking {
        val notAudio = app.importShared(listOf(shared("notes.pdf", mime = "application/pdf"))).single()
        assertTrue(notAudio is Imported.Refused)
        val unreadable = app.importShared(listOf(SharedFile("x.wav", null, null) { null })).single()
        assertTrue(unreadable is Imported.Refused)
        val empty = app.importShared(listOf(shared("y.wav", ByteArray(0)))).single()
        assertTrue(empty is Imported.Refused)
        assertTrue(app.db.recordings().toSend().isEmpty())
        assertEquals(0, app.dir.listFiles()?.size ?: 0)
    }

    @Test
    fun `with no name, the type gives the extension and the file's date the time`() = runBlocking {
        val id = (app.importShared(listOf(shared(null, mime = "audio/amr", modified = 1_700_000_000_000))).single() as Imported.Added).id
        val r = app.db.recordings().get(id)!!
        assertEquals("amr", r.ext)
        assertEquals(1_700_000_000_000, r.recordedAt)
        assertTrue(r.title.startsWith("Optagelse "))
    }

    @Test
    fun `extensions and types`() {
        assertEquals("m4a", Importer.extensionFor("Call.M4A", null))
        assertEquals("wav", Importer.extensionFor("no extension", "audio/x-wav"))
        assertEquals("mp3", Importer.extensionFor(null, "audio/mpeg; charset=binary"))
        assertEquals("3gp", Importer.extensionFor("rec.3gp", "audio/3gpp"))
        assertNull(Importer.extensionFor("doc.txt", "text/plain"))
        assertNull(Importer.extensionFor(null, "audio/x-unknown"))
        // MediaStore renames a copy whose type does not match its name.
        assertEquals("audio/mp4", Importer.mimeFor("m4a"))
        assertEquals("audio/aac", Importer.mimeFor("aac"))
    }

    @Test
    fun `when the call was, from the names call recorders give`() {
        val now = local(2026, 11, 29, 12, 0, 0)
        assertEquals(local(2026, 11, 28, 14, 30, 5), Importer.dateInName("Anna_20261128_143005.m4a", now))
        assertEquals(local(2026, 11, 28, 14, 30, 5), Importer.dateInName("Call recording Anna_261128_143005.m4a", now))
        assertEquals(local(2026, 11, 28, 14, 30, 5), Importer.dateInName("Call with Anna 2026-11-28 14-30-05.wav", now))
        assertEquals(local(2026, 11, 28, 14, 30, 0), Importer.dateInName("+4512345678_2026-11-28_14.30.mp3", now))
        assertNull(Importer.dateInName("Møde med Anna.m4a", now))
        assertNull("not a date", Importer.dateInName("Anna_20261345_993005.m4a", now))
        assertNull("in the future", Importer.dateInName("Anna_20291128_143005.m4a", now))
        assertNull("a phone number", Importer.dateInName("Call 12345678.m4a", now))
    }

    @Test
    fun `what the app says after importing`() {
        assertNull("one file simply opens", importNotice(listOf(Imported.Added("a"))))
        assertEquals("This recording is already here.", importNotice(listOf(Imported.Already("a"))))
        assertEquals(
            "2 recordings added. They go to Fennec with the next send. x.pdf is not an audio file Fennec can read.",
            importNotice(listOf(Imported.Added("a"), Imported.Added("b"), Imported.Refused("x.pdf", "x.pdf is not an audio file Fennec can read."))),
        )
    }
}
