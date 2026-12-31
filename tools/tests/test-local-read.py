"""#88: run actual local-reader check, metadata readers and source selection offline.

Use JAVA_HOME and cached Kotlin dependencies as in test-upstream-presence.py.
Only SQLite :memory: and a fresh temporary folder; no Android, HTTP or live data.
Run the production Image.decode ownership/error path with JVM ImageIO in place of
Android Coil. No format/header heuristics are substituted into the application.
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
provider = read('gallery/EhGalleryProvider')
activity = read('ui/GalleryActivity')
assert activity.count('getStringExtra(LocalReadTransfer.EXTRA)') == 2
assert 'LocalReadTransfer.take(localKey, info, mPage)' in activity
assert 'provider.setLocalStart(mPage, image)' in activity
assert 'obtainSpiderQueen(mGalleryInfo, SpiderQueen.MODE_READ, hasLocalStart)' in provider
assert 'doPrepare(localStart)' in part(queen, '    private val prepareJob = launchIO {', '    private fun failPrepare()')
image_source = read('../image/Image')
code = r'''
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withPermit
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
    val queenLock=Any()
''' + part(queen, '        internal fun acceptsLocalStart(', '        // Called from the detail page.') + r'''
}
object Settings { var downloadLocation:UniFile?=null }
val caller=Thread.currentThread()
suspend fun <T> withIOContext(block:suspend CoroutineScope.()->T) = withContext(Dispatchers.IO, block)
// This fixture uses real local files. The resolver-backed branch is exercised by test-upstream-presence.py.
abstract class TreeDocumentFile(file:File):UniFile(file) {
    abstract val needsChildListing:Boolean
    abstract fun findFirstFile(names:List<String>):UniFile?
}
open class UniFile(val file:File) {
    val uri get()=file
    fun openFileDescriptor(mode:String):Descriptor = error("API 34+ branch only")
    val isDirectory get()=file.isDirectory
    fun subFile(name:String) = UniFile(File(file,name))
    fun findFile(name:String) = subFile(name).takeIf { it.file.exists() }
    fun openInputStream():InputStream {
        check(Thread.currentThread() !== caller)
        return file.inputStream()
    }
    companion object { fun fromFile(file:File):UniFile?=UniFile(file) }
}
sealed interface ImageSource:AutoCloseable
interface UniFileSource:ImageSource { val source:UniFile }
interface ByteBufferSource:ImageSource { val source:java.nio.ByteBuffer }
class Descriptor:AutoCloseable { val fd=0; override fun close() {} }
const val isAtLeastU=true
fun isGif(fd:Int)=false
fun mmap(fd:Int):java.nio.ByteBuffer?=null
fun munmap(buffer:java.nio.ByteBuffer) {}
fun rewriteGifSource(buffer:java.nio.ByteBuffer) {}
sealed class CoilImage
class BitmapImage:CoilImage()
class DrawableImage:CoilImage() {
    val drawable get()=this; val intrinsicWidth=2; val intrinsicHeight=2
    fun setBounds(a:Int,b:Int,c:Int,d:Int) {}
}
class Image(val data:CoilImage, val src:ImageSource) {
    init { live++ }
    var recycled=false
    fun recycle(){ check(!recycled); recycled=true; live--; if(data is DrawableImage) src.close() }
    companion object {
        var live=0; var reads=0; var animated=false
        private fun decodeCoil(data:Any, visible:()->Boolean):CoilImage {
            check(Thread.currentThread() !== caller)
            reads++
            (data as File).inputStream().use { checkNotNull(ImageIO.read(it)) }
            return if (animated) DrawableImage() else BitmapImage()
        }
''' + part(image_source, '        suspend fun decode(src:', '        @JvmStatic') + r'''
    }
}
// Run the real queue/decode decision including the missing-source recovery branch.
class Decoder(val mSpiderDen:SpiderDen) {
    val queue get()=this; val mSemaphore=kotlinx.coroutines.sync.Semaphore(1)
    val STATE_FAILED=-1; val DECODE_ERROR="decode failed"; var failed=0;var recovered=0;var success=0
    fun getPageState(index:Int) = 2
    suspend fun await(index:Int) {}
    val STATE_NONE=0; fun updatePageState(index:Int,state:Int) {}
    fun recoverMissing(index:Int,reset:()->Unit):Boolean { recovered++;return false }
    fun notifyGetImageSuccess(index:Int,image:Image) {success++;image.recycle()}
    fun notifyGetImageFailure(index:Int,error:String) { check(error==DECODE_ERROR);failed++ }
    suspend fun request(index:Int)=withContext(Dispatchers.IO){doInJob(index)}
''' + part(queen, '            private suspend fun doInJob(index: Int, recoverMissing:', '\n        }\n    }\n\n    companion object') + r'''
}
fun png():ByteArray=ByteArrayOutputStream().apply {
    check(ImageIO.write(BufferedImage(3,2,BufferedImage.TYPE_INT_RGB),"png",this))
}.toByteArray()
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
''' + part(den, '        internal fun localImageSource(', '        private fun perDownloadDir(') + '''
    }
}
''' + read('spider/LocalRead')[read('spider/LocalRead').index('internal fun localSpiderInfo('):] + r'''
typealias GalleryInfo=DownloadInfo
object SimpleHandler {
    fun getInstance()=this
    var scheduled:Runnable?=null
    fun postDelayed(r:Runnable,delay:Long){check(delay>0 && scheduled==null);scheduled=r}
    fun removeCallbacks(r:Runnable){if(scheduled===r)scheduled=null}
}
''' + read('spider/LocalReadTransfer').split('import java.util.UUID')[1] + read('gallery/ReadingWindow').split('\n',1)[1] + r'''
class ColdReader(val galleryInfo:DownloadInfo) {
    val MODE_READ=0;val STATE_NONE=0;val STATE_FINISHED=2;val SPIDER_INFO_FILENAME=".ehviewer"
    val mSpiderDen=this;var downloadDir:UniFile?=null;var mOldDownloadDir:UniFile?=null
    var mOldHashMap:MutableMap<String,Int>?=null;var mDownloadReference=0;var mode=MODE_READ
    lateinit var mSpiderInfo:SpiderInfo;lateinit var mPageStateArray:IntArray;val resetDuringPrepare=false
    val startPage get()=mSpiderInfo.startPage;val size get()=mPageStateArray.size
    var network=0;var requests=0;var preloads=0
    fun readSpiderInfoFromInternet():SpiderInfo? {network++;return null}
    fun getPTokenFromMultiPageViewer(gid:Long,token:String,info:SpiderInfo){network++}
    fun SpiderInfo.saveToUniFile(file:UniFile){error("unexpected metadata write")}
    fun putStartPage(i:Int){};fun notifyGetPages(p:Int){}
    fun request(i:Int){requests++};fun cancelRequest(i:Int){}
    fun preloadPages(list:List<Int>,span:Pair<Int,Int>,parallel:Boolean,nearest:Int?){preloads++}
    fun getPageState(i:Int)=mPageStateArray[i];fun updatePageState(i:Int,s:Int){mPageStateArray[i]=s}
    fun awaitReady()=this::mPageStateArray.isInitialized
    suspend fun open(local:Boolean)=withContext(Dispatchers.IO){doPrepare(local)}
''' + part(queen, '    private suspend fun doPrepare(', '    suspend fun awaitReady()') + part(queen, '    internal fun acceptDecodedStart(', '    suspend fun awaitStartPage()') + part(queen,'    private fun readSpiderInfoFromLocal()', '    private suspend fun readSpiderInfoFromInternet()') + r'''
}
class Provider(val mSpiderQueen:ColdReader) {
    val size get()=mSpiderQueen.size
    val partial=mutableMapOf<Int,Float>();val preloadCount=2;val parallelPreload=false
    var delivered=0;fun notifyPageSucceed(index:Int,it:Image){delivered++;it.recycle()}
    fun notifyPagePercent(index:Int,f:Float){};fun isCached(index:Int)=false;fun isPageLoaded(index:Int)=false
    fun invalidateRequest(index:Int){};fun request(index:Int)=onRequest(index)
''' + part(provider,'    private val window =','    // A preload') + part(provider,'    private var bindingsChanged','    private val preloadCount') + part(provider,'    private var localPage','    override fun start()') + part(provider,'    override fun bindPage(', '    override fun onForceRequest(').replace('override ', '') + part(provider,'    override suspend fun awaitReady()', '    override val isReady:').replace('override ', '') + r'''
    fun stop(){
''' + part(provider,'        firstImage.getAndSet(null)?.recycle()', '        mSpiderQueen.removeOnSpiderListener(this)') + r'''
    }
}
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
        check(canStartLocalRead(row) { index, image ->
            check(Thread.currentThread() === caller && verified == null && !image.recycled)
            verified=index; false // Decline ownership: production must recycle this decoded image.
        } == allowed)
        check(Image.live==0)
        check(verified == if (allowed) expectedPage else null)
        check(sCache.live==0 && spiderInfoCache.live==0)
    }
    expect(false) // imported record alone
    page.writeBytes(byteArrayOf(1,2)); expect(false) // no metadata -> ordinary reader would fetch details
    meta.writeBytes(good)
    val valid=png()
    val decoder=Decoder(SpiderDen(gid,UniFile(dir),SpiderQueen.MODE_READ))
    val broken=listOf(byteArrayOf(7), "not an image".toByteArray(), valid.copyOf(33))
    for (data in broken) { page.writeBytes(data);decoder.request(1) }
    page.writeBytes(valid);decoder.request(1)
    check(decoder.failed==3 && decoder.recovered==0 && decoder.success==1 && Image.live==0)
    println("CONTROL: SpiderQueen + Image.decode (JVM ImageIO): three decode errors, zero missing-source retries, one valid page")
    for (data in broken) {
        page.writeBytes(data)
        check(!canStartLocalRead(row)) { "#88 opened a non-decodable ${data.size}-byte start page" }
    }
    page.writeBytes(valid)
    suspend fun ticket():String {
        var key=""
        check(canStartLocalRead(row){i,img->LocalReadTransfer.launch(row,i,img){key=it}})
        check(key.isNotBlank() && Image.live==1)
        return key
    }
    val firstKey=ticket();val key=ticket()
    check(LocalReadTransfer.take(firstKey,row,1)==null && LocalReadTransfer.take(key,row,0)==null)
    check(LocalReadTransfer.take(key,DownloadInfo(gid,"wrong",3),1)==null)
    val cold=ColdReader(row);val local=Provider(cold);val reads=Image.reads
    local.setLocalStart(1,checkNotNull(LocalReadTransfer.take(key,row,1)))
    check(LocalReadTransfer.take(key,row,1)==null && SimpleHandler.scheduled==null)
    cold.open(true);check(local.awaitReady() && cold.getPageState(1)==2)
    local.bindPage(1);local.onViewport(1,1)
    check(cold.network==0 && cold.requests==0 && cold.preloads==0 && local.delivered==1 && Image.reads==reads)
    local.bindPage(2);local.onViewport(2,2);check(cold.requests==1 && cold.preloads==1)
    local.stop();check(Image.live==0)
    val expired=ticket();SimpleHandler.scheduled!!.run();check(LocalReadTransfer.take(expired,row,1)==null && Image.live==0)
    val stale=ticket();records[gid]=DownloadInfo(gid,token,3);check(LocalReadTransfer.take(stale,row,1)==null && Image.live==0);records[gid]=row
    val disappeared=ticket();val lost=ColdReader(row);val waiting=Provider(lost)
    waiting.setLocalStart(1,checkNotNull(LocalReadTransfer.take(disappeared,row,1)))
    check(meta.delete());lost.open(true);check(!waiting.awaitReady() && lost.network==0);waiting.stop();check(Image.live==0)
    val ordinary=ColdReader(row);ordinary.open(false);check(ordinary.network==1)
    val old=File(root,"old");check(old.mkdir());names[gid+1]=old.name
    File(old,".ehviewer").writeBytes(cbor.encodeToByteArray(SpiderInfo(gid+1,token,2)))
    meta.writeBytes(cbor.encodeToByteArray(SpiderInfo(gid,token,3,startPage=1,upgradeFrom=gid+1)))
    val upgrade=ColdReader(row);upgrade.open(true);check(upgrade.network==0)
    val regular=ColdReader(row);regular.open(false);check(regular.network==1)
    val normal=Provider(regular);normal.bindPage(1);normal.onViewport(1,1);check(regular.requests==1 && regular.preloads==1)
    meta.writeBytes(good)
    println("PASS #88: single-use handoff, timeout/replacement/stop, cold preparation, no second decode or speculative requests, normal reader control")
    val before=Image.reads
    page.writeBytes(valid); expect(true)
    check(Image.reads==before+1)
    println("PASS #88: rejected one-byte, junk and header-only PNG, restored page succeeds with one decode")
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
    val first=File(dir,"00000001.jpg"); first.writeBytes(valid)
    expect(false); check(!meta.exists())
    meta.writeBytes(cbor.encodeToByteArray(SpiderInfo(gid,token,3,startPage=-1))); expect(true,0)
    val last=File(dir,"00000003.jpg"); last.writeBytes(valid)
    meta.writeBytes(cbor.encodeToByteArray(SpiderInfo(gid,token,3,startPage=9))); expect(true,2)
    meta.writeBytes(good)
    println("PASS #88: verified index, lower/upper clamp, progress reset, lost metadata, active reader conflict, callback on caller thread")
    for (state in listOf(-1,0,1,2,4)) { row.state=state; expect(false) }; row.state=3
    names[gid]="../book"; expect(false); names[gid]=dir.name
    meta.writeText("VERSION2\n1\n$gid\n$token\n0\n1\n1\n3\n"); expect(true)
    page.writeBytes(byteArrayOf()); expect(false)
    page.writeBytes(valid); expect(true)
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
    val image=File(root,"page"); image.writeBytes(valid); sCache.files[getImageKey(gid,1)]=image
    expect(true)
    // Download mode never substitutes an image cache hit for a saved page.
    check(SpiderDen(gid,UniFile(dir),1).getImageSource(1)==null)
    check(SpiderDen(gid,UniFile(dir),SpiderQueen.MODE_READ).getImageSource(1)!!.use { it.source.file==image })
    image.writeBytes(byteArrayOf()); expect(false); image.writeBytes(byteArrayOf(1))
    check(image.delete()); expect(false) // stale cache snapshot is closed even when opening throws
    image.writeBytes(valid)
    Image.animated=true
    var held:Image?=null
    check(canStartLocalRead(row){ _, img -> held=img;true })
    check(sCache.live==1 && Image.live==1);held!!.recycle()
    check(sCache.live==0 && Image.live==0)
    ProgressFiles.next={ ProgressFiles.next={throw CancellationException()} }
    try { canStartLocalRead(row);error("cancel after decode swallowed") } catch (_:CancellationException) {}
    check(sCache.live==0 && Image.live==0)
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
