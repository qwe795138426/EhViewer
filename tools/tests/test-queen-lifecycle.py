"""Run the real registry, preparation, reader failure and delayed release code on the JVM.
Only synthetic metadata, IO counters and host UI doubles. No Android process or network.
"""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(os.environ.get('ZHVIEWER_TEST_ROOT', Path(__file__).resolve().parents[2]))
src = root / 'app/src/main/java/com/hippo/ehviewer'
queen = (src / 'spider/SpiderQueen.kt').read_text()
provider = (src / 'gallery/EhGalleryProvider.kt').read_text()
activity = (src / 'ui/GalleryActivity.kt').read_text()
coroutines = (src / '../util/CoroutinesExtensions.kt').read_text()


def part(s, start, end):
    i = s.index(start)
    return s[i:s.index(end, i)]


# Include the actual LongSparseArray, acquisition and release methods, not a fake map or
# independently constructed cold readers. Keep the delayed Runnable, advance time by hand.
code = '''
import androidx.collection.LongSparseArray
import androidx.collection.set
import androidx.lifecycle.Lifecycle
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlin.coroutines.CoroutineContext
''' + part(coroutines, 'fun CoroutineScope.launchIO(', 'fun CoroutineScope.launchNonCancellable') + part(coroutines, 'inline fun <reified T : Throwable>', 'suspend inline fun <T> runInterruptibleOkio') + '''
annotation class Mode
object Log { fun e(tag:String,msg:String,t:Throwable) {} }
class GalleryInfo(val gid:Long,val token:String="fixture")
class SpiderInfo(val pages:Int=3,var startPage:Int=1)
object Source {
    @Volatile var local:SpiderInfo? = null
    @Volatile var remote:SpiderInfo? = SpiderInfo()
    @Volatile var fault=false
    var barrier: CompletableDeferred<Unit>?=null
}
object ProgressFiles {
    suspend fun await(gid:Long){ Source.barrier?.await() }
    fun write(gid:Long,f:()->Unit)=f()
}
object SpiderDen { val isDirectory=true;fun getGalleryDownloadDir(gid:Long)=this }
fun localSpiderInfo(dir:Any?,gid:Long,token:String,rejectMismatch:Boolean):SpiderInfo? {
    check(rejectMismatch); if(Source.fault) throw java.io.IOException("lost grant")
    return Source.local
}
class SpiderQueen private constructor(val galleryInfo:GalleryInfo,localStart:Boolean):CoroutineScope {
    override val coroutineContext = Dispatchers.IO + Job()
    val mSpiderDen=this;var downloadDir:SpiderDen?=null;val mode=MODE_READ
    lateinit var mSpiderInfo:SpiderInfo
    @Volatile lateinit var mPageStateArray:IntArray
    val startPage get()=mSpiderInfo.startPage;val size get()=mPageStateArray.size
    val reads get()=mReadReference;val downloads get()=mDownloadReference
    val closed get()=!isActive;var writes=0;var network=0;var opens=0
    interface OnSpiderListener {fun onPrepareFailed(){};fun onGetPages(n:Int){} }
    private val mSpiderListeners=mutableListOf<OnSpiderListener>()
    val listenerCount get()=synchronized(mSpiderListeners){mSpiderListeners.size}
    fun readSpiderInfoFromLocal()=Source.local
    fun readSpiderInfoFromInternet():SpiderInfo? {network++;return Source.remote}
    fun writeSpiderInfoToLocal(){writes++}
    fun readerStopped(){};fun updateMode(){};fun putStartPage(i:Int){}
    var visible:Boolean?=null
    fun setReaderVisible(value:Boolean){visible=value}
    fun prepareUpgrade(localStart:Boolean){opens++}
    fun getPageState(i:Int)=mPageStateArray[i];fun updatePageState(i:Int,s:Int){mPageStateArray[i]=s}
''' + part(queen,'    private var mReadReference','    fun notifyGet509(') + part(queen,'    val isReady\n','    @Synchronized\n    private fun updateMode') + part(queen,'    private fun setMode(', '    private suspend fun prepareUpgrade(') + part(queen,'    suspend fun awaitReady()', '    val size\n') + '''
    companion object {
        const val MODE_READ=0; const val MODE_DOWNLOAD=1;const val STATE_NONE=0;const val STATE_FINISHED=2
        const val TAG="Queen"
''' + part(queen,'        private val sQueenMap =','        private val PTOKEN_FAILED_MESSAGE') + part(queen,'        fun obtainSpiderQueen(', '        fun readPreviews(') + '''
        fun mapped(gid:Long)=sQueenMap[gid]
    }
}
class Image {var recycled=false;fun recycle(){check(!recycled);recycled=true}}
object SimpleHandler {
    val pending=mutableListOf<Runnable>()
    fun getInstance()=this
    fun postDelayed(task:Runnable,ms:Long){check(ms==3000L);pending.add(task)}
    fun advance(){pending.toList().also{pending.clear()}.forEach{it.run()}}
}
open class GalleryProvider2 {open fun start(){};open fun stop(){};open suspend fun awaitReady()=false}
class EhGalleryProvider(val mGalleryInfo:GalleryInfo): GalleryProvider2(), SpiderQueen.OnSpiderListener {
    lateinit var mSpiderQueen:SpiderQueen
''' + part(provider,'    internal fun setReaderVisible(', '    override val startPage').replace('= obtainSpiderQueen(', '= SpiderQueen.obtainSpiderQueen(') + part(provider,'    override suspend fun awaitReady()', '    override val isReady:') + provider[provider.index('    private class ReleaseTask'):].replace('releaseSpiderQueen(it,', 'SpiderQueen.releaseSpiderQueen(it,') + '''
object R {object string {const val local_read_unavailable=1;const val error_reading_failed=2}}
object Toast {
    const val LENGTH_LONG=1;const val LENGTH_SHORT=0
    fun makeText(a:GalleryActivity,id:Int,len:Int)=Notice(a,id)
}
class Notice(val a:GalleryActivity,val id:Int){fun show(){a.tips.add(id)}}
class GalleryActivity(val ui:CoroutineContext) {
    class HostLifecycle { var currentState=Lifecycle.State.CREATED }
    val lifecycle=HostLifecycle()
    val tips=mutableListOf<Int>();var isFinishing=false;var started=0;var stopped=0
    var mGalleryProvider:GalleryProvider2?=null
    val lifecycleScope=CoroutineScope(Job()+Dispatchers.Default)
    suspend fun withUIContext(block:suspend CoroutineScope.()->Unit)=withContext(ui.minusKey(Job),block)
    fun setGallery(){started++};fun finish(){isFinishing=true}
    fun releaseGallery(){mGalleryProvider?.let{it.stop();stopped++};mGalleryProvider=null}
    fun open(provider:EhGalleryProvider){mGalleryProvider=provider;startProvider(provider)}
    suspend fun waitForStart(){lifecycleScope.coroutineContext.job.children.toList().joinAll()}
''' + part(activity,'    private fun startProvider(', '    private fun onRestore(') + '''}
fun main()=runBlocking {
    val info=GalleryInfo(71);val ui=coroutineContext
    fun current()=SpiderQueen.mapped(info.gid)
    fun open(local:Boolean):Triple<GalleryActivity,SpiderQueen,Image?> {
        val a=GalleryActivity(ui);val provider=EhGalleryProvider(info)
        val image=if(local) Image().also{provider.setLocalStart(1,it)} else null
        a.open(provider);return Triple(a,provider.mSpiderQueen,image)
    }
    withTimeout(8_000) {
        // Rebinding must apply visibility immediately, before readiness or a later lifecycle callback.
        val host=GalleryActivity(ui)
        for (state in listOf(Lifecycle.State.CREATED, Lifecycle.State.STARTED, Lifecycle.State.CREATED, Lifecycle.State.RESUMED)) {
            host.lifecycle.currentState=state
            val retained=current()
            host.open(EhGalleryProvider(info))
            val attached=checkNotNull(current())
            check(retained==null || retained===attached)
            check(attached.visible==state.isAtLeast(Lifecycle.State.STARTED)) { "stale visibility on bind: $state" }
            host.waitForStart();host.releaseGallery()
        }
        SimpleHandler.advance();check(current()==null)
        println("PASS retained Queen visibility synchronized on bind before readiness (CREATED/STARTED/CREATED/RESUMED)")
        // The file vanished after verification. Close, but do not run the delayed release yet.
        val (bad,old,image)=open(true);bad.waitForStart()
        check(!old.isReady && old.network==0 && bad.started==0 && bad.isFinishing && bad.tips==listOf(1))
        bad.releaseGallery();check(image!!.recycled && bad.stopped==1 && old.listenerCount==0)
        check(old.reads==1 && SimpleHandler.pending.size==1)
        val (normal,next)=open(false);normal.waitForStart()
        check(next!==old && next.network==1 && normal.started==1 && normal.tips.isEmpty()) {
            "#88 ordinary reopen reused failed local Queen=${next===old}; ordinary remote=${next.network}, starts=${normal.started}, refs=${old.reads}"
        }
        check(old.network==0 && current()===next && next.reads==1)
        SimpleHandler.advance()
        check(old.closed && old.reads==0 && old.writes==0 && current()===next && !next.closed)
        val (again,same)=open(false);again.waitForStart();check(same===next && next.reads==2 && next.network==1)
        normal.releaseGallery();SimpleHandler.advance();check(current()===next && next.reads==1 && !next.closed)
        again.releaseGallery();SimpleHandler.advance();check(current()==null && next.closed && next.writes==1)
        println("PASS failed strict -> immediate ordinary success before 3s; old release cannot erase successor; healthy reuse and last-reference stop")
        // A normal network miss also needs feedback, not an immortal blank Activity.
        Source.remote=null
        val (offline,miss)=open(false);offline.waitForStart()
        check(miss.network==1 && current()==null && offline.tips==listOf(2) && offline.isFinishing && offline.started==0)
        offline.releaseGallery();SimpleHandler.advance();check(miss.closed && miss.reads==0)
        Source.fault=true
        val (denied,failed,unclaimed)=open(true);denied.waitForStart();denied.releaseGallery()
        check(current()==null && failed.network==0 && denied.tips==listOf(1) && unclaimed!!.recycled)
        Source.fault=false;Source.local=SpiderInfo()
        val (retry,ok,held)=open(true);retry.waitForStart();SimpleHandler.advance()
        check(current()===ok && ok.network==0 && ok.opens==1 && retry.started==1 && !held!!.recycled && failed.closed)
        val dl=SpiderQueen.obtainSpiderQueen(info,SpiderQueen.MODE_DOWNLOAD);check(dl===ok && ok.downloads==1)
        retry.releaseGallery();SimpleHandler.advance();check(held!!.recycled && ok.reads==0 && !ok.closed && current()===ok)
        SpiderQueen.releaseSpiderQueen(dl,SpiderQueen.MODE_DOWNLOAD);check(ok.closed && current()==null && ok.downloads==0)
        println("PASS normal failure feedback, strict IO failure, restored strict one start, mixed read/download ownership and rollback")
        Source.local=null;Source.barrier=CompletableDeferred()
        val (a,q,i)=open(true);val (b,q2,_)=open(false);check(q===q2 && q.reads==2)
        val pendingDownload=SpiderQueen.obtainSpiderQueen(info,SpiderQueen.MODE_DOWNLOAD)
        var early=0;var late=0
        val earlyListener=object:SpiderQueen.OnSpiderListener {override fun onPrepareFailed(){early++}}
        val lateListener=object:SpiderQueen.OnSpiderListener {override fun onPrepareFailed(){late++}}
        pendingDownload.addOnSpiderListener(earlyListener)
        Source.barrier!!.complete(Unit);a.waitForStart();b.waitForStart()
        check(q.network==0 && a.tips==listOf(1) && b.tips==listOf(2) && current()==null)
        check(a.stopped==1 && b.stopped==1 && i!!.recycled)
        pendingDownload.addOnSpiderListener(lateListener)
        check(q===pendingDownload && early==1 && late==1 && q.listenerCount==2)
        pendingDownload.removeOnSpiderListener(earlyListener);pendingDownload.removeOnSpiderListener(lateListener)
        a.releaseGallery();b.releaseGallery();SimpleHandler.advance();check(!q.closed && q.reads==0 && q.downloads==1)
        SpiderQueen.releaseSpiderQueen(pendingDownload,SpiderQueen.MODE_DOWNLOAD)
        check(q.closed && q.downloads==0 && q.listenerCount==0)
        println("PASS failure before/after listener registration, joined owners release once without stopping another owner")
        Source.barrier=CompletableDeferred()
        val (stale,previous,owned)=open(true)
        stale.releaseGallery();Source.barrier!!.complete(Unit);stale.waitForStart()
        check(stale.tips.isEmpty() && !stale.isFinishing && owned!!.recycled && previous.network==0)
        SimpleHandler.advance();check(previous.closed && previous.reads==0 && current()==null)
        Source.barrier=CompletableDeferred()
        val (closing,closingQueen,_)=open(true);closing.isFinishing=true
        Source.barrier!!.complete(Unit);closing.waitForStart()
        check(closing.tips.isEmpty() && closing.stopped==1 && closingQueen.network==0)
        SimpleHandler.advance();check(closingQueen.closed && current()==null)
        println("PASS stopped or finishing owner has no stale toast and no retained reader")
        Source.barrier=null
        repeat(32){val (v,m,_)=open(true);v.waitForStart();check(current()==null && m.network==0);v.releaseGallery();SimpleHandler.advance();check(m.closed)}
        println("PASS joined failure notifies both owners without implicit fetch; 32 fast failures detach before await returns")
    }
}
'''
cache = Path.home() / '.gradle/caches/modules-2/files-2.1'


def dep(group, name, version):
    return str(next((cache / group / name / version).glob(f'*/{name}-{version}.jar')))


compiler = [dep('org.jetbrains.kotlin', 'kotlin-' + n, '2.3.21') for n in
            ('stdlib', 'compiler-embeddable', 'reflect', 'script-runtime', 'daemon-embeddable')]
compiler += [dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.10.2'),dep('org.jetbrains','annotations','23.0.0')]
libs = ':'.join([compiler[0], compiler[-2], dep('androidx.collection','collection-jvm','1.7.0'),
                 dep('androidx.lifecycle','lifecycle-common-jvm','2.11.0')])
java = [str(Path(os.environ['JAVA_HOME']) / 'bin/java'), '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Xms16m', '-Xmx192m']
with tempfile.TemporaryDirectory() as td:
    test = Path(td) / 'Test.kt'
    test.write_text(code)
    subprocess.run(java + ['-cp', ':'.join(compiler), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib',
                           '-no-reflect', '-nowarn', '-Xbackend-threads=1', '-jvm-target', '17', '-classpath', libs,
                           '-d', td, str(test)], check=True)
    subprocess.run(java + ['-cp', td + ':' + libs, 'TestKt'], check=True, timeout=15)
