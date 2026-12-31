"""#88: run actual local-reader check, metadata readers and source selection offline.

Use JAVA_HOME and cached Kotlin dependencies as in test-upstream-presence.py.
Only SQLite :memory: and a fresh temporary folder; no Android, HTTP or live data.
"""
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import tempfile

src = Path(__file__).resolve().parents[2] / 'app/src/main/java/com/hippo/ehviewer'


def read(name):
    return (src / (name + '.kt')).read_text()


def part(text, start, end):
    first = text.index(start)
    return text[first:text.index(end, first)]


# These are the three list queries used to populate Favorites and the manager's maps.
with sqlite3.connect(':memory:') as db:
    gallery = 'GID INTEGER PRIMARY KEY, TOKEN TEXT, TITLE TEXT, TITLE_JPN TEXT, THUMB TEXT, CATEGORY INTEGER, POSTED TEXT, UPLOADER TEXT, RATING REAL, SIMPLE_LANGUAGE TEXT'
    db.execute(f'CREATE TABLE LOCAL_FAVORITES (TIME INTEGER, {gallery})')
    db.execute(f'CREATE TABLE DOWNLOADS (STATE INTEGER, LEGACY INTEGER, TIME INTEGER, LABEL TEXT, {gallery})')
    db.execute('CREATE TABLE DOWNLOAD_DIRNAME (GID INTEGER PRIMARY KEY, DIRNAME TEXT)')
    db.execute("INSERT INTO LOCAL_FAVORITES(TIME,GID,TOKEN) VALUES(2,71,'sample')")
    db.execute("INSERT INTO DOWNLOADS(STATE,TIME,GID,TOKEN) VALUES(3,1,71,'sample'),(1,3,72,'other')")
    db.execute("INSERT INTO DOWNLOAD_DIRNAME VALUES(71,'book')")

    def rows(dao):
        sql = re.search(r'@Query\("([^"]+)"\)\s+override fun list\(', read('dao/' + dao))[1]
        return db.execute(sql).fetchall()

    gid = rows('LocalFavoritesDao')[0][1]
    state, _, _, _, _, token, *_ = next(r for r in rows('DownloadsDao') if r[4] == gid)
    dirname = dict(rows('DownloadDirnameDao'))[gid]


den = read('spider/SpiderDen')
queen = read('spider/SpiderQueen')
info = read('spider/SpiderInfo')
manager = read('download/DownloadManager')
assert 'localSpiderInfo(mSpiderDen.downloadDir, galleryInfo.gid, galleryInfo.token)' in queen
assert 'readSpiderInfoFromLocal() ?: readSpiderInfoFromInternet()' in queen
code = r'''
import java.io.File
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.serialization.*
import kotlinx.serialization.cbor.Cbor
import okio.buffer
import okio.source

annotation class MainThread
object Log { fun e(tag:String, message:String, error:Throwable) {} }
object NumberUtils { fun parseIntSafely(s:String, fallback:Int) = s.toIntOrNull() ?: fallback }
class DownloadInfo(val gid:Long, var token:String?, var state:Int) {
    companion object { const val STATE_FINISH = 3 }
}
object DownloadManager {
    val mAllInfoMap = mutableMapOf<Long, DownloadInfo>()
    val mAllDownloadDirname = mutableMapOf<Long, String>()
''' + '\n'.join(line for line in manager.splitlines() if 'fun getDownloadInfo(' in line or 'fun getDownloadDirname(' in line) + r'''
}
object ProgressFiles {
    var next: () -> Unit = {}
    suspend fun await(gid:Long) { val block=next; next={}; block() }
}
object SpiderQueen {
    const val MODE_READ=0; const val SPIDER_INFO_FILENAME=".ehviewer"
    data class Active(val galleryInfo:DownloadInfo, val startPage:Int, val size:Int=3, val isReady:Boolean=true)
    val sQueenMap=mutableMapOf<Long,Active>()
''' + part(queen, '        internal fun acceptsLocalStart(', '        // Called from the detail page.') + r'''
}
object Settings { var downloadLocation:UniFile?=null }
val caller=Thread.currentThread()
suspend fun <T> withIOContext(block:suspend CoroutineScope.()->T) = withContext(Dispatchers.IO, block)
class UniFile(val file:File) {
    val isDirectory get()=file.isDirectory
    fun subFile(name:String) = UniFile(File(file,name))
    fun findFile(name:String) = subFile(name).takeIf { it.file.exists() }
    fun openInputStream():InputStream {
        check(Thread.currentThread() !== caller)
        return file.inputStream()
    }
    companion object { fun fromFile(file:File):UniFile?=UniFile(file) }
}
interface UniFileSource:AutoCloseable { val source:UniFile }
class Cache {
    val files=mutableMapOf<String,File>()
    var live=0
    inner class Snapshot(file:File):AutoCloseable {
        val data=file.toPath()
        init { live++ }
        override fun close() { live-- }
    }
    fun openSnapshot(key:String) = files[key]?.let { Snapshot(it) }
}
val sCache=Cache()
val spiderInfoCache=Cache()
''' + next(l for l in read('client/EhCacheKeyFactory').splitlines() if 'fun getImageKey(' in l) + '\n' + part(info, '@Serializable', 'private val spiderInfoCache') + part(info, 'fun readFromUniFile(', 'fun SpiderInfo.saveToUniFile(') + part(info, 'fun readFromCache(', 'fun SpiderInfo.saveToCache(') + info[info.index('private fun readLegacySpiderInfo('):] + r'''
class SpiderDen(val mGid:Long, val downloadDir:UniFile?, val mode:Int) {
''' + part(den, '    fun getImageSource(', '    // Preserve exact byte') + '''
    companion object {
''' + part(read('gallery/GalleryProvider2'), '        val SUPPORT_IMAGE_EXTENSIONS', '\n    }') + '''
        val COMPAT_IMAGE_EXTENSIONS = SUPPORT_IMAGE_EXTENSIONS + ".jpeg"
''' + part(den, '        internal fun localImageSource(', '        fun getGalleryDownloadDir(') + '''
    }
}
''' + read('spider/LocalRead').split('import kotlinx.coroutines.CancellationException')[1] + r'''
fun main(args:Array<String>) = runBlocking {
    val root=File(args[0]); val dir=File(root,args[4]); check(dir.mkdir())
    Settings.downloadLocation=UniFile(root)
    val gid=args[1].toLong(); val token=args[2]; val row=DownloadInfo(gid,token,args[3].toInt())
    val records=DownloadManager.mAllInfoMap; val names=DownloadManager.mAllDownloadDirname
    records[gid]=row; names[gid]=dir.name
    val meta=File(dir,".ehviewer"); val page=File(dir,"00000002.jpeg")
    val good=cbor.encodeToByteArray(SpiderInfo(gid,token,3,startPage=1))
    suspend fun expect(allowed:Boolean, expectedPage:Int=1) {
        var verified:Int?=null
        check(canStartLocalRead(row) { check(Thread.currentThread() === caller && verified == null); verified=it } == allowed)
        check(verified == if (allowed) expectedPage else null)
        check(sCache.live==0 && spiderInfoCache.live==0)
    }
    expect(false) // imported record alone
    page.writeBytes(byteArrayOf(1,2)); expect(false) // no metadata -> ordinary reader would fetch details
    meta.writeBytes(good); expect(true)
    check(canStartLocalRead(row)) // Boolean-only callers retain their existing contract.
    val active=SpiderQueen.Active(row,1)
    SpiderQueen.sQueenMap[gid]=active; expect(true)
    for (other in listOf(active.copy(startPage=0),active.copy(size=0),active.copy(isReady=false),
            active.copy(galleryInfo=DownloadInfo(gid,"other",3)))) {
        SpiderQueen.sQueenMap[gid]=other; expect(false)
    }
    SpiderQueen.sQueenMap.clear()
    // Simulate a reset while local storage is busy. The probed page must not be reused.
    ProgressFiles.next={ ProgressFiles.next={ meta.writeBytes(cbor.encodeToByteArray(SpiderInfo(gid,token,3,startPage=0))) } }
    expect(false)
    ProgressFiles.next={ ProgressFiles.next={ meta.delete() } }
    val first=File(dir,"00000001.jpg"); first.writeBytes(byteArrayOf(6))
    expect(false); check(!meta.exists())
    meta.writeBytes(cbor.encodeToByteArray(SpiderInfo(gid,token,3,startPage=-1))); expect(true,0)
    val last=File(dir,"00000003.jpg"); last.writeBytes(byteArrayOf(7))
    meta.writeBytes(cbor.encodeToByteArray(SpiderInfo(gid,token,3,startPage=9))); expect(true,2)
    meta.writeBytes(good)
    println("PASS #88: verified index, lower/upper clamp, progress reset, lost metadata, active reader conflict, callback on caller thread")
    for (state in listOf(-1,0,1,2,4)) { row.state=state; expect(false) }; row.state=3
    names[gid]="../book"; expect(false); names[gid]=dir.name
    meta.writeText("VERSION2\n1\n$gid\n$token\n0\n1\n1\n3\n"); expect(true)
    page.writeBytes(byteArrayOf()); expect(false)
    page.writeBytes(byteArrayOf(5)); expect(true)
    for (bad in listOf(SpiderInfo(gid+1,token,3),SpiderInfo(gid,"wrong",3),SpiderInfo(gid,token,0))) {
        meta.writeBytes(cbor.encodeToByteArray(bad)); expect(false)
    }
    meta.writeText("corrupt"); expect(false)
    val cached=File(root,"cached"); cached.writeBytes(good); spiderInfoCache.files[gid.toString()]=cached
    expect(true)
    meta.writeBytes(cbor.encodeToByteArray(SpiderInfo(gid+1,token,3)))
    expect(false) // conflicting folder + matching cache cannot identify this download
    check(withContext(Dispatchers.IO) { localSpiderInfo(UniFile(dir),gid,token)?.gid } == gid) // normal reader unchanged
    check(meta.delete()); expect(true); check(page.delete()); expect(false)
    val image=File(root,"page"); image.writeBytes(byteArrayOf(9)); sCache.files[getImageKey(gid,1)]=image
    expect(true)
    // Download mode never substitutes an image cache hit for a saved page.
    check(SpiderDen(gid,UniFile(dir),1).getImageSource(1)==null)
    check(SpiderDen(gid,UniFile(dir),SpiderQueen.MODE_READ).getImageSource(1)!!.use { it.source.file==image })
    image.writeBytes(byteArrayOf()); expect(false); image.writeBytes(byteArrayOf(1))
    check(image.delete()); expect(false) // stale cache snapshot is closed even when opening throws
    image.writeBytes(byteArrayOf(1))
    ProgressFiles.next={ records[gid]=DownloadInfo(gid,token,3) }; expect(false); records[gid]=row
    ProgressFiles.next={ records.remove(gid) }; expect(false); records[gid]=row
    ProgressFiles.next={ row.state=1 }; expect(false); row.state=3
    ProgressFiles.next={ names[gid]="changed" }; expect(false); names[gid]=dir.name
    ProgressFiles.next={ row.token="changed" }; expect(false); row.token=token
    ProgressFiles.next={ throw CancellationException() }
    try { canStartLocalRead(row); error("cancellation swallowed") } catch (_:CancellationException) {}
    expect(true)
    println("PASS #88: DAO list -> live record; CBOR/legacy, resume .jpeg, cache and download mode, stale/missing data, retry, cancellation, closed snapshots")
}
'''
cache = Path.home() / '.gradle/caches/modules-2/files-2.1'


def jar(group, name, version):
    return str(next((cache / group / name / version).glob(f'*/{name}-{version}.jar')))


def kotlin(name):
    return jar('org.jetbrains.kotlin', 'kotlin-' + name, '2.3.21')


compiler = [kotlin(name) for name in ('stdlib', 'compiler-embeddable', 'reflect', 'script-runtime', 'daemon-embeddable')]
compiler += [jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.10.2'), jar('org.jetbrains', 'annotations', '23.0.0')]
libs = [compiler[0], compiler[-2], jar('com.squareup.okio', 'okio-jvm', '3.18.2')]
libs += [jar('org.jetbrains.kotlinx', f'kotlinx-serialization-{name}-jvm', '1.12.0') for name in ('core', 'cbor')]
java = [str(Path(os.environ['JAVA_HOME']) / 'bin/java'), '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Xms16m', '-Xmx192m']
with tempfile.TemporaryDirectory() as tmp:
    test = Path(tmp) / 'Test.kt'
    test.write_text(code)
    subprocess.run(java + ['-cp', ':'.join(compiler), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib',
                           '-no-reflect', '-nowarn', '-Xbackend-threads=1', '-jvm-target', '17', '-classpath', ':'.join(libs),
                           '-Xplugin=' + kotlin('serialization-compiler-plugin-embeddable'), '-d', tmp, str(test)], check=True)
    subprocess.run(java + ['-cp', ':'.join([tmp] + libs), 'TestKt', tmp, str(gid), token, str(state), dirname], check=True, timeout=20)
