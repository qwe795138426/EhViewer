from pathlib import Path
import os, subprocess, tempfile
root=Path(__file__).resolve().parents[2]
home=Path.home(); cache=home/'.gradle/caches/modules-2/files-2.1'
def dep(g,n,v): return str(next((cache/g/n/v).glob(f'*/{n}-{v}.jar')))
k=[dep('org.jetbrains.kotlin','kotlin-'+s,'2.3.21') for s in ('stdlib','compiler-embeddable','reflect','script-runtime','daemon-embeddable')]
k += [dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.10.2'),dep('org.jetbrains','annotations','23.0.0')]
java=[str(Path(os.environ['JAVA_HOME'])/'bin/java'),'-XX:ActiveProcessorCount=1','-XX:+UseSerialGC','-Xms16m','-Xmx192m']
service=(root/'app/src/main/java/com/hippo/ehviewer/download/DownloadService.kt').read_text()
start=service[service.index('        try {\n            startForeground(ID_DOWNLOADING'):service.index('\n    override fun onDestroy()',service.index('        try {\n            startForeground(ID_DOWNLOADING'))]
# The extracted block includes the enclosing onCreate closing brace.
start=start[:start.rfind('\n    }')]
method=service[service.index('    override fun onStartCommand('):service.index('\n    private fun handleIntent(',service.index('    override fun onStartCommand('))]
crash=(root/'app/src/main/java/com/hippo/ehviewer/Crash.kt').read_text()
reflection=crash[crash.index('private fun joinIfStringArray'):crash.index('\nobject Crash')]
fixture='''
class Intent
open class Service { open fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = -1 }
object Log { fun w(tag: String, message: String, failure: RuntimeException) {} }
class Manager { var clears=0; fun setDownloadListener(listener: Any?) { if (listener == null) clears++ } }
class Builder { fun build() = Any() }
class Probe : Service() {
 companion object { const val ID_DOWNLOADING=1; const val START_NOT_STICKY=2; const val START_STICKY=3 }
 private var foregroundDenied=false
 val mDownloadManager: Manager? = Manager()
 val mDownloadingBuilder: Builder? = Builder()
 var failure: Throwable? = null
 var stops=0; var lastStop=-1; var handled=0
 fun startForeground(id: Int, notification: Any) { failure?.let { throw it } }
 fun stopSelf() { stops++ }
 fun stopSelf(id: Int) { stops++; lastStop=id }
 fun handleIntent(intent: Intent?) { handled++ }
 fun create() {
@START@
 }
@METHOD@
}
@REFLECTION@
class Fields { companion object { @JvmField val visible = "ok"; @JvmField val array = arrayOf("one", "two"); private val hidden="secret" } }
fun main() {
 val ok=Probe(); ok.create(); check(ok.onStartCommand(Intent(),0,7)==3); check(ok.handled==1 && ok.stops==0 && ok.mDownloadManager!!.clears==0)
 val denied=Probe(); denied.failure=SecurityException("test"); denied.create(); check(denied.mDownloadManager!!.clears==1 && denied.stops==1)
 check(denied.onStartCommand(Intent(),0,42)==2 && denied.handled==0 && denied.lastStop==42)
 val fatal=Probe(); fatal.failure=LinkageError("test"); try { fatal.create(); error("Error was swallowed") } catch (_: LinkageError) {}
 val info=collectClassStaticInfo(Fields::class.java); check("visible=ok" in info && "array=one, two" in info && "hidden=" !in info)
 println("PASS: foreground success, denial, fatal propagation and partial crash metadata")
}
'''.replace('@START@',start).replace('@METHOD@',method).replace('@REFLECTION@',reflection)
with tempfile.TemporaryDirectory(prefix='zhviewer-upstream-service-') as temp:
 temp=Path(temp); source=temp/'Test.kt'; source.write_text(fixture)
 subprocess.run(java+['-cp',':'.join(k),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-nowarn','-Xbackend-threads=1','-classpath',k[0],'-d',str(temp/'classes'),str(source)],check=True)
 subprocess.run(java+['-cp',str(temp/'classes')+':'+k[0],'TestKt'],check=True)
