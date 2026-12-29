from pathlib import Path
import os, subprocess, tempfile
root=Path(__file__).resolve().parents[2]
home=Path.home(); cache=home/'.gradle/caches/modules-2/files-2.1'
def dep(g,n,v): return str(next((cache/g/n/v).glob(f'*/{n}-{v}.jar')))
k=[dep('org.jetbrains.kotlin','kotlin-'+s,'2.3.21') for s in ('stdlib','compiler-embeddable','reflect','script-runtime','daemon-embeddable')]
k += [dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.10.2'),dep('org.jetbrains','annotations','23.0.0')]
coroutines=dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.11.0')
java=[str(Path(os.environ['JAVA_HOME'])/'bin/java'),'-XX:ActiveProcessorCount=1','-XX:+UseSerialGC','-Xms16m','-Xmx192m']
source=(root/'app/src/main/java/com/hippo/ehviewer/client/ProfileCheck.kt').read_text()
method=source[source.index('    suspend fun verifyAndCommit('):source.index('\n    fun isolatedClient(',source.index('    suspend fun verifyAndCommit('))]
fixture='''
import kotlinx.coroutines.*
class OkHttpClient
class NotLoggedInException: Exception()
object ProfileParser { data class Result(val displayName: String?) }
object ProfileCheck {
@METHOD@
}
fun main() = runBlocking {
 val client=OkHttpClient(); var commits=0
 suspend fun commit(p: ProfileParser.Result) { commits++ }
 val bad=runCatching { ProfileCheck.verifyAndCommit(client, { throw IllegalStateException() }, ::commit) }
 check(bad.isFailure && commits==0)
 val blank=runCatching { ProfileCheck.verifyAndCommit(client, { ProfileParser.Result(" ") }, ::commit) }
 check(blank.exceptionOrNull() is NotLoggedInException && commits==0)
 val cancelled=runCatching { withContext(Job()) { ProfileCheck.verifyAndCommit(client, { currentCoroutineContext().cancel(); ProfileParser.Result("fixture") }, ::commit) } }
 check(cancelled.exceptionOrNull() is CancellationException && commits==0)
 ProfileCheck.verifyAndCommit(client, { ProfileParser.Result("fixture") }, ::commit)
 check(commits==1)
 println("PASS: failed, blank and cancelled verification preserve session; success commits once")
}
'''.replace('@METHOD@',method)
with tempfile.TemporaryDirectory(prefix='zhviewer-upstream-login-') as d:
 d=Path(d); f=d/'Test.kt'; f.write_text(fixture); cp=k[0]+':'+coroutines
 subprocess.run(java+['-cp',':'.join(k),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-nowarn','-Xbackend-threads=1','-classpath',cp,'-d',str(d/'classes'),str(f)],check=True)
 subprocess.run(java+['-cp',str(d/'classes')+':'+cp,'TestKt'],check=True)
