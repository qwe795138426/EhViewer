"""Exercise actual DownloadManager lifecycle and notification code with controlled Android substitutes."""
from pathlib import Path
import os, subprocess, tempfile

root = Path(os.environ.get('ZHVIEWER_TEST_ROOT', str(Path(__file__).resolve().parents[2])))
source = (root/'app/src/main/java/com/hippo/ehviewer/download/DownloadManager.kt').read_text()
cache = Path.home()/'.gradle/caches/modules-2/files-2.1'
def dep(g,n,v): return str(next((cache/g/n/v).glob(f'*/{n}-{v}.jar')))
k=[dep('org.jetbrains.kotlin','kotlin-'+s,'2.3.21') for s in ('stdlib','compiler-embeddable','reflect','script-runtime','daemon-embeddable')]
k += [dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.10.2'),dep('org.jetbrains','annotations','23.0.0')]
java=[str(Path(os.environ['JAVA_HOME'])/'bin/java'),'-XX:ActiveProcessorCount=1','-XX:+UseSerialGC','-Xms16m','-Xmx192m']

def part(start,end): return source[source.index(start):source.index(end,source.index(start))]
ensure=part('    private fun ensureDownload() {','\n    fun startDownload(')
stop=part('    private fun stopCurrentDownloadInternal(): DownloadInfo? {','\n    // Update in DB\n    // Update mDownloadListener\n    private fun stopRangeDownloadInternal')
if '    private class DownloadSession : OnSpiderListener {' in source:
    callbacks=part('    private class DownloadSession : OnSpiderListener {','\n    interface DownloadInfoListener')
    declaration='object DownloadManager'
    session_field=part('    private var mCurrentSession:', '\n\n    init')
else:
    callbacks=part('    override fun onGetPages(pages: Int) {','\n    interface DownloadInfoListener')
    declaration='object DownloadManager : OnSpiderListener'
    session_field=''
task=part('    private class NotifyTask : Runnable {','\n    internal class SpeedReminder')
constants=part('    private val TAG = DownloadManager::class.java.simpleName','\n    private fun MutableList<DownloadInfo>.sortByDateDescending')
code=r'''import SpiderQueen.OnSpiderListener
import java.util.LinkedList
class Image
class DownloadInfo(val gid:Long) {
 var state=STATE_NONE; var speed:Long=0; var remaining:Long=0; var total=0; var finished=0; var downloaded=0; var legacy=0; val label:String?=null
 companion object { const val STATE_NONE=0; const val STATE_DOWNLOAD=2; const val STATE_FINISH=3; const val STATE_FAILED=4 }
}
class SpiderQueen(val gid:Long) {
 interface OnSpiderListener {
  fun onPrepareFailed() {}; fun onGetPages(pages:Int); fun onGet509(index:Int); fun onPageDownload(index:Int,contentLength:Long,receivedSize:Long,bytesRead:Int)
  fun onPageSuccess(index:Int,finished:Int,downloaded:Int,total:Int); fun onPageFailure(index:Int,error:String?,finished:Int,downloaded:Int,total:Int)
  fun onFinish(finished:Int,downloaded:Int,total:Int); fun onGetImageSuccess(index:Int,image:Image?); fun onGetImageFailure(index:Int,error:String?)
 }
 val listeners=mutableListOf<OnSpiderListener>()
 fun addOnSpiderListener(l:OnSpiderListener){ synchronized(listeners) { listeners.add(l) } }
 fun removeOnSpiderListener(l:OnSpiderListener){ synchronized(listeners) { check(listeners.remove(l)) } }
 companion object {
  const val MODE_DOWNLOAD=1; val releases=mutableListOf<Long>(); val queens=mutableMapOf<Long,SpiderQueen>()
  fun obtainSpiderQueen(info:DownloadInfo, mode:Int)=queens.getOrPut(info.gid){ SpiderQueen(info.gid) }
  fun releaseSpiderQueen(q:SpiderQueen,mode:Int){ releases.add(q.gid) }
 }
}
object Log { fun e(tag:String,msg:String){} }
object EhDB { val writes=mutableListOf<Triple<Long,Int,Int>>(); fun putDownloadInfo(i:DownloadInfo){ writes.add(Triple(i.gid,i.state,i.finished)) } }
class ConcurrentPool<T>(val n:Int) { private val list=mutableListOf<T>(); fun pop():T?=if(list.isEmpty()) null else list.removeAt(list.lastIndex); fun push(x:T){ if(list.size<n) list.add(x) } }
class SimpleHandler {
 val tasks=java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
 fun post(r:Runnable){tasks.add(r)}
 fun runNext(){checkNotNull(tasks.poll()).run()}
 fun drain(){while(true) (tasks.poll() ?: return).run()}
 companion object { private val handler=SimpleHandler(); fun getInstance()=handler }
}
class SpeedReminder {
 var bytes=0; var done=0; var finishes=0
 fun start(){}; fun stop(){ bytes=0 }; fun onDownload(i:Int,c:Long,r:Long,b:Int){bytes+=b}
 fun onDone(i:Int){done++}; fun onFinish(){finishes++}
}
interface DownloadInfoListener { fun onUpdate(i:DownloadInfo,l:List<DownloadInfo>) }
interface DownloadListener { fun onStart(i:DownloadInfo); fun onCancel(i:DownloadInfo); fun onGet509(); fun onGetPage(i:DownloadInfo); fun onFinish(i:DownloadInfo) }
class Recorder:DownloadListener {
 val events=mutableListOf<String>()
 override fun onStart(i:DownloadInfo){events.add("start:${i.gid}")}; override fun onCancel(i:DownloadInfo){events.add("cancel:${i.gid}")}
 override fun onGet509(){events.add("509")}; override fun onGetPage(i:DownloadInfo){events.add("page:${i.gid}")}; override fun onFinish(i:DownloadInfo){events.add("finish:${i.gid}:${i.state}")}
}
@DECL@ {
 private val mWaitList=LinkedList<DownloadInfo>(); private val mSpeedReminder=SpeedReminder()
 private val mDownloadInfoListeners=mutableListOf<DownloadInfoListener?>(); private val mNotifyTaskPool=ConcurrentPool<NotifyTask?>(5)
 private var mDownloadListener:DownloadListener?=null; private var mCurrentTask:DownloadInfo?=null; private var mCurrentSpider:SpiderQueen?=null
@SESSION_FIELD@
 private fun getInfoListForLabel(label:String?):List<DownloadInfo>?=listOf()
@ENSURE@
@STOP@
@CALLBACKS@
@TASK@
@CONSTANTS@
 fun listener(x:DownloadListener){mDownloadListener=x}
 fun queue(x:DownloadInfo){mWaitList.add(x)}
 fun ensure()=ensureDownload()
 fun stop()=stopCurrentDownloadInternal()
 fun current()=mCurrentTask
 fun spider()=mCurrentSpider!!
 fun bytes()=mSpeedReminder.bytes
 fun completions()=mSpeedReminder.finishes
}
fun main(){
 val handler=SimpleHandler.getInstance(); val listener=Recorder(); DownloadManager.listener(listener)
 fun begin(gid:Long):Pair<DownloadInfo,SpiderQueen> { val i=DownloadInfo(gid); DownloadManager.queue(i); DownloadManager.ensure(); return i to DownloadManager.spider() }
 fun emitAll(s:SpiderQueen) { val l=s.listeners.single(); l.onGetPages(9); l.onGet509(0); l.onPageDownload(0,100,40,40); l.onPageSuccess(0,1,1,9); l.onPageFailure(1,"network",2,1,9); l.onFinish(9,9,9) }
 val (a,sa)=begin(101); emitAll(sa); DownloadManager.stop(); val (b,sb)=begin(202)
 val writes=EhDB.writes.size; val events=listener.events.toList(); val releases=SpiderQueen.releases.toList()
 handler.drain()
 check(DownloadManager.current()===b && b.state==DownloadInfo.STATE_DOWNLOAD && b.total == -1 && b.finished == 0 && DownloadManager.bytes()==0 && EhDB.writes.size==writes && listener.events==events && SpiderQueen.releases==releases) { "old A events affected new B: state=${b.state} total=${b.total} active=${DownloadManager.current()?.gid} events=${listener.events}" }
 println("PASS: all six stale callbacks discarded after cancel and start of another task")
 val live=sb.listeners.single(); live.onGetPages(3); live.onPageDownload(0,100,40,40); live.onPageFailure(0,"disconnect",1,0,3); handler.drain()
 check(b.total==3 && b.finished==1 && DownloadManager.bytes()==40)
 live.onPageSuccess(0,2,1,3); live.onFinish(2,1,3); live.onFinish(2,1,3); handler.runNext(); handler.runNext()
 check(b.state==DownloadInfo.STATE_FAILED && b.legacy==1 && DownloadManager.current()==null && listener.events.contains("finish:202:4"))
 DownloadManager.queue(b); DownloadManager.ensure(); handler.drain()
 check(DownloadManager.current()===b && b.state==DownloadInfo.STATE_DOWNLOAD) { "late failure ended restart of same DownloadInfo" }
 val retry=DownloadManager.spider().listeners.single(); retry.onPageDownload(0,100,25,25); retry.onPageSuccess(0,3,3,3); retry.onFinish(3,3,3); handler.drain()
 check(b.state==DownloadInfo.STATE_FINISH && DownloadManager.current()==null && listener.events.contains("finish:202:3"))
 println("PASS: active failure persists; late notification cannot end retry of same task and reconnect completes")
 val (c,sc)=begin(303); sc.listeners.single().onFinish(2,2,2); DownloadManager.stop()
 val (c2,sc2)=begin(303); check(sc===sc2); handler.drain()
 check(DownloadManager.current()===c2 && c2.state==DownloadInfo.STATE_DOWNLOAD)
 sc2.listeners.single().onPageDownload(0,100,10,10); sc2.listeners.single().onPageSuccess(0,1,1,1); sc2.listeners.single().onFinish(1,1,1); handler.drain()
 check(c2.state==DownloadInfo.STATE_FINISH && DownloadManager.current()==null && listener.events.contains("finish:303:3"))
 println("PASS: same-gid restart ignores old completion; fresh retry completes")
 val (d,sd)=begin(404); DownloadManager.queue(DownloadInfo(505)); val old=sd.listeners.single(); old.onFinish(1,1,1); old.onFinish(1,1,1); handler.drain()
 check(d.state==DownloadInfo.STATE_FINISH && DownloadManager.current()?.gid==505L && DownloadManager.current()?.state==DownloadInfo.STATE_DOWNLOAD)
 DownloadManager.stop(); handler.drain(); check(DownloadManager.current()==null)
 println("PASS: duplicate old completion cannot finish next queued download")
 val (e,se)=begin(606); se.listeners.single().onFinish(1,1,1); DownloadManager.stop(); val before=listener.events.toList(); handler.drain()
 check(DownloadManager.current()==null && e.state==DownloadInfo.STATE_NONE && listener.events==before)
 println("PASS: cancelled last task remains stopped when delayed events arrive")
 val (lost,qLost)=begin(608); val lostListener=qLost.listeners.single()
 DownloadManager.queue(DownloadInfo(609));val released=SpiderQueen.releases.size
 lostListener.onPrepareFailed();lostListener.onPrepareFailed();handler.drain()
 check(lost.state==DownloadInfo.STATE_FAILED && lost.legacy == -1 && lost.total == -1 && lost.finished==0)
 check(qLost.listeners.isEmpty() && SpiderQueen.releases.drop(released)==listOf(608L))
 val successor=DownloadManager.current()!!;check(successor.gid==609L && successor.state==DownloadInfo.STATE_DOWNLOAD)
 lostListener.onPrepareFailed();handler.drain();check(DownloadManager.current()===successor)
 DownloadManager.spider().listeners.single().onFinish(1,1,1);handler.drain()
 check(successor.state==DownloadInfo.STATE_FINISH && DownloadManager.current()==null)
 println("PASS: failed preparation releases download once, stale failure cannot stop successor")
 val (_,sRace)=begin(707); DownloadManager.queue(DownloadInfo(808))
 val inside=java.util.concurrent.CountDownLatch(1); val proceed=java.util.concurrent.CountDownLatch(1)
 val worker=Thread {
  synchronized(sRace.listeners) {
   val callback=sRace.listeners.single(); inside.countDown(); check(proceed.await(2,java.util.concurrent.TimeUnit.SECONDS)); callback.onFinish(1,1,1)
  }
 }
 worker.start(); check(inside.await(2,java.util.concurrent.TimeUnit.SECONDS))
 val stopping=Thread { DownloadManager.stop(); DownloadManager.ensure() }; stopping.start()
 val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
 while(stopping.state!=Thread.State.BLOCKED && System.nanoTime()<deadline) Thread.yield()
 check(stopping.state==Thread.State.BLOCKED) { "stop did not wait for listener lock" }
 proceed.countDown(); worker.join(2000); stopping.join(2000); check(!worker.isAlive && !stopping.isAlive)
 handler.drain(); check(DownloadManager.current()?.gid==808L && DownloadManager.current()?.state==DownloadInfo.STATE_DOWNLOAD)
 DownloadManager.spider().listeners.single().onFinish(1,1,1); handler.drain(); check(DownloadManager.current()==null)
 println("PASS: callback holding listener lock can enqueue while stop waits; next session survives")
}
'''
for key,value in {'@DECL@':declaration,'@SESSION_FIELD@':session_field,'@ENSURE@':ensure,'@STOP@':stop,'@CALLBACKS@':callbacks,'@TASK@':task,'@CONSTANTS@':constants}.items(): code=code.replace(key,value)
with tempfile.TemporaryDirectory(prefix='zhviewer-download-session-') as td:
 t=Path(td); f=t/'Test.kt'; f.write_text(code)
 subprocess.run(java+['-cp',':'.join(k),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-jvm-target','17','-no-stdlib','-no-reflect','-nowarn','-Xbackend-threads=1','-classpath',k[0],'-d',str(t/'classes'),str(f)],check=True)
 subprocess.run(java+['-cp',str(t/'classes')+':'+k[0],'TestKt'],timeout=20,check=True)
