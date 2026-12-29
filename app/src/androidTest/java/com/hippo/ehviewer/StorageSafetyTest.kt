package com.hippo.ehviewer

import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.dao.EhDatabase
import com.hippo.ehviewer.dao.QuickSearch
import com.hippo.ehviewer.spider.SpiderDen
import com.hippo.unifile.UniFile
import com.hippo.unifile.publishDocument
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageSafetyTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val docs = FaultDocuments
    private val authority = "${ctx.packageName}.faults"
    private val root = File(ctx.cacheDir, "faults-${UUID.randomUUID()}")
    private val tag = "StorageSafety"

    @Before fun start() {
        check(ctx.packageName == "org.moedog.ehviewer.debug")
        check(root.mkdir())
        docs.directory = root
    }

    @After fun cleanup() {
        docs.names.clear()
        docs.afterMove = null
        docs.fault = ""
        check(root.deleteRecursively())
    }

    @Test fun backupRoundTripAndProviderFaults() {
        val db = Room.inMemoryDatabaseBuilder(ctx, EhDatabase::class.java).build()
        val target = Room.inMemoryDatabaseBuilder(ctx, EhDatabase::class.java).build()
        val backup = DatabaseBackup(db)
        val restore = DatabaseBackup(target)
        val id = docs.create("old.db")
        val old = DocumentsContract.buildDocumentUri(authority, id)
        fun staging() = (ctx.databaseList() + ctx.cacheDir.list().orEmpty())
            .filter { it.startsWith("export-") || it.startsWith("import-") }.toSet()
        val before = staging()
        try {
            db.quickSearchDao().insert(QuickSearch(1, "source"))
            target.quickSearchDao().insert(QuickSearch(1, "target"))
            backup.exportDB(ctx, old)
            val original = docs.file(id).readBytes()
            check(original.size > 4096)
            db.quickSearchDao().insert(QuickSearch(2, "later"))
            assertTrue(runCatching { backup.exportDB(ctx, old) }.isFailure)
            for (failure in listOf("readonly", "short", "revoked", "disconnect")) {
                val fresh = docs.create("$failure.db")
                docs.fault = failure
                if (failure == "disconnect" || failure == "revoked") {
                    assertTrue(runCatching { restore.importDB(ctx, old) }.isFailure)
                }
                if (failure != "disconnect") {
                    assertTrue(runCatching { backup.exportDB(ctx, DocumentsContract.buildDocumentUri(authority, fresh)) }.isFailure)
                }
                assertEquals(if (failure == "short") 3L else 0L, docs.file(fresh).length())
                assertArrayEquals(original, docs.file(id).readBytes())
                assertEquals("target", target.quickSearchDao().list().single().name)
                assertEquals(2, db.quickSearchDao().list().size)
                Log.i(tag, "backup $failure: rejected, old bytes=${original.size}, source=2 destination=1")
            }
            docs.fault = ""
            restore.importDB(ctx, old)
            assertEquals(setOf("target", "source"), target.quickSearchDao().list().map { it.name }.toSet())
            assertEquals(before, staging())
            Log.i(tag, "backup: verified merge, no private staging files")
        } finally {
            db.close()
            target.close()
        }
    }

    private val image = ByteArray(32768) { it.toByte() }
    private val name = "00000001.png"
    @Test fun imageExportRequiresVerifiedNewDocument() {
        val id = docs.create(name)
        val uri = DocumentsContract.buildDocumentUri(authority, id)
        val cache = File(root, "image").apply { writeBytes(image) }
        docs.fault = "short"
        assertTrue(runCatching { publishDocument(ctx, uri, cache) }.isFailure)
        assertEquals(3L, docs.file(id).length())
        docs.fault = ""
        assertTrue(runCatching { publishDocument(ctx, uri, cache) }.isFailure)
        assertEquals(3L, docs.file(id).length())
        val fresh = docs.create("new.png")
        publishDocument(ctx, DocumentsContract.buildDocumentUri(authority, fresh), cache)
        assertArrayEquals(image, docs.file(fresh).readBytes())
        Log.i(tag, "image export: short write rejected, existing document untouched, fresh bytes verified")
    }

    private fun den() = SpiderDen(BaseGalleryInfo()).apply {
        downloadDir = UniFile.fromTreeUri(ctx, DocumentsContract.buildTreeDocumentUri(authority, docs.root))!!
    }

    private suspend fun transfer(den: SpiderDen): Boolean = Response.Builder()
        .request(Request.Builder().url("https://example.invalid/").build())
        .protocol(Protocol.HTTP_1_1).code(200).message("fixture")
        .body(image.toResponseBody("image/png".toMediaType())).build().use {
            den.saveFromHttpResponse(0, it) { _, _, _ -> }
        }

    @Test fun replacementAndRollback() = runBlocking {
        val den = den()
        docs.file(docs.create(name)).writeText("original")
        for (failure in listOf("short", "deny", "publish", "suffix", "cancel", "rollback")) {
            docs.fault = failure
            if (failure == "cancel") {
                val task = launch(start = CoroutineStart.LAZY) {
                    val running = currentCoroutineContext().job
                    docs.afterMove = { running.cancel() }
                    transfer(den)
                }
                task.join()
                assertTrue(task.isCancelled)
                docs.afterMove = null
            } else {
                assertFalse(runCatching { transfer(den) }.getOrDefault(false))
            }
            val (id, actual) = docs.names.entries.single()
            if (failure == "rollback") assertTrue(actual.startsWith("$name.") && actual.endsWith(".bak"))
            else assertEquals(name, actual)
            assertEquals("original", docs.file(id).readText())
            assertEquals(1, root.list()!!.size)
            Log.i(tag, "tree $failure: original intact, backup=${actual.endsWith(".bak")}, no .part")
            if (failure == "rollback") docs.names[id] = name
        }
        docs.fault = ""
        assertTrue(transfer(den))
        assertEquals(name, docs.names.values.single())
        assertArrayEquals(image, docs.file(docs.names.keys.single()).readBytes())
        assertEquals(name, SpiderDen.findImageFile(den.downloadDir!!, 0)?.name)
        assertEquals(1, root.list()!!.size)
        Log.i(tag, "tree replaced: opaque ID changed, verified ${image.size} bytes, no leftovers")
        Unit
    }

    @Test fun copyDoesNotTruncateExistingPage() {
        val den = den()
        val local = File(root, "local").apply { mkdir() }
        File(local, name).writeBytes(image)
        val source = UniFile.fromFile(local)!!
        docs.file(docs.create(name)).writeText("original")
        docs.fault = "publish"
        assertFalse(den.copyFromUniFileToDownloadDir(source, 0, 0))
        assertEquals("original", docs.file(docs.names.keys.single()).readText())
        docs.fault = ""
        assertTrue(den.copyFromUniFileToDownloadDir(source, 0, 0))
        assertArrayEquals(image, docs.file(docs.names.keys.single()).readBytes())
        assertArrayEquals(image, File(local, name).readBytes())
    }

    @Test fun downloadCommandsRetainTheirOrder() {
        val gid = -System.nanoTime().coerceAtLeast(1L)
        val db = EhApplication.ehDatabase
        val label = "test-${UUID.randomUUID()}"
        val item = DownloadInfo().apply { this.gid = gid }
        val ui = InstrumentationRegistry.getInstrumentation()
        check(db.downloadsDao().load(gid) == null && db.downloadDirnameDao().load(gid) == null)
        try {
            ui.runOnMainSync {
                val row = EhDB.addDownloadLabel(label)
                row.label = "$label-2"
                EhDB.updateDownloadLabel(row)
                EhDB.removeDownloadLabel(row)
                EhDB.putDownloadInfo(item)
                item.state = DownloadInfo.STATE_FINISH
                item.time = 42
                item.label = label
                EhDB.putDownloadInfo(item)
                item.label = null
                item.state = DownloadInfo.STATE_NONE
                EhDB.putDownloadDirname(gid, "fixture")
                EhDB.removeDownloadDirname(gid)
            }
            EhDB.awaitDownloadWrites()
            val saved = checkNotNull(db.downloadsDao().load(gid))
            assertEquals(DownloadInfo.STATE_FINISH, saved.state)
            assertEquals(42L, saved.time)
            assertEquals(label, saved.label)
            assertNull(db.downloadDirnameDao().load(gid))
            assertFalse(db.downloadLabelDao().list().any { it.label?.startsWith(label) == true })
            Log.i(tag, "download queue: snapshot and immediate add/rename/delete verified")
        } finally {
            EhDB.awaitDownloadWrites()
            db.downloadsDao().delete(item)
            db.downloadDirnameDao().deleteByKey(gid)
            db.downloadLabelDao().list().filter { it.label?.startsWith(label) == true }.forEach(db.downloadLabelDao()::delete)
        }
    }

    @Test fun pauseAndInterruptedProcess() {
        val uri = Uri.parse("content://${ctx.packageName}.history-probe")
        val id = UUID.randomUUID().toString()
        fun probe(action: String, expected: Int): Int {
            val bundle = checkNotNull(ctx.contentResolver.call(uri, action, id, null))
            val threads = checkNotNull(bundle.getStringArrayList("threads"))
            val pid = bundle.getInt("pid")
            Log.i(tag, "history $action pid=$pid page=${bundle.getInt("page")}/20 slot=${bundle.getInt("slot")} threads=$threads")
            assertTrue(pid > 1 && pid != Process.myPid())
            assertTrue(threads.isNotEmpty() && "main" !in threads)
            if (action != "busy") assertEquals(expected, bundle.getInt("page"))
            assertEquals(20, bundle.getInt("total"))
            assertEquals(2, bundle.getInt("slot"))
            return pid
        }
        try {
            probe("pause", 6)
            probe("reopen", 6)
            val before = probe("display", 14)
            Process.killProcess(before)
            Thread.sleep(500)
            assertNotEquals(before, probe("reopen", 14))
            val busy = probe("busy", 18)
            Process.killProcess(busy)
            Thread.sleep(500)
            assertNotEquals(busy, probe("reopen", 18))
        } finally {
            ctx.deleteDatabase("probe-$id.db")
            File(ctx.cacheDir, "probe-$id.db.lck").delete()
        }
    }
}
