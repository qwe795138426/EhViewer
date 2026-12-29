from pathlib import Path
import os, subprocess, tempfile
root=Path(__file__).resolve().parents[2]
home=Path.home(); cache=home/'.gradle/caches/modules-2/files-2.1'
def dep(g,n,v): return str(next((cache/g/n/v).glob(f'*/{n}-{v}.jar')))
k=[dep('org.jetbrains.kotlin','kotlin-'+s,'2.3.21') for s in ('stdlib','compiler-embeddable','reflect','script-runtime','daemon-embeddable')]
k += [dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.10.2'),dep('org.jetbrains','annotations','23.0.0')]
java=[str(Path(os.environ['JAVA_HOME'])/'bin/java'),'-XX:ActiveProcessorCount=1','-XX:+UseSerialGC','-Xms16m','-Xmx192m']
source=(root/'app/src/main/java/com/hippo/ehviewer/spider/SpiderDen.kt').read_text()
method=source[source.index('    fun containsExistingImage('):source.index('\n    operator fun contains(',source.index('    fun containsExistingImage('))]
fixture='''
class SpiderQueen { annotation class Mode; companion object { const val MODE_READ=0; const val MODE_DOWNLOAD=1 } }
class Den(var cache: Boolean, var downloaded: Boolean) {
 fun containInCache(index: Int) = cache
 fun containInDownloadDir(index: Int) = downloaded
@METHOD@
}
fun main() {
 for (cached in listOf(false,true)) for (downloaded in listOf(false,true)) {
  val den=Den(cached,downloaded)
  check(den.containsExistingImage(1, SpiderQueen.MODE_READ) == (cached || downloaded))
  check(den.containsExistingImage(1, SpiderQueen.MODE_DOWNLOAD) == downloaded)
 }
 println("PASS: actual local presence predicate across read/download and cache/destination combinations")
}
'''.replace('@METHOD@',method)
with tempfile.TemporaryDirectory(prefix='zhviewer-upstream-presence-') as d:
 d=Path(d); f=d/'Test.kt'; f.write_text(fixture)
 subprocess.run(java+['-cp',':'.join(k),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-nowarn','-Xbackend-threads=1','-classpath',k[0],'-d',str(d/'classes'),str(f)],check=True)
 subprocess.run(java+['-cp',str(d/'classes')+':'+k[0],'TestKt'],check=True)
