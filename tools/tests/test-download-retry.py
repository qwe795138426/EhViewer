"""Exercise production retry/length checks against a local HTTP server; storage is simulated."""
from pathlib import Path
import os, subprocess, tempfile
root=Path(__file__).resolve().parents[2]
cache=Path.home()/'.gradle/caches/modules-2/files-2.1'
def dep(g,n,v): return str(next((cache/g/n/v).glob(f'*/{n}-{v}.jar')))
k=[dep('org.jetbrains.kotlin','kotlin-'+s,'2.3.21') for s in ('stdlib','compiler-embeddable','reflect','script-runtime','daemon-embeddable')]
k += [dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.10.2'),dep('org.jetbrains','annotations','23.0.0')]
cp=[k[0],dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.11.0')]
java=[str(Path(os.environ['JAVA_HOME'])/'bin/java'),'-XX:ActiveProcessorCount=1','-XX:+UseSerialGC','-Xms16m','-Xmx192m']
queen=(root/'app/src/main/java/com/hippo/ehviewer/spider/SpiderQueen.kt').read_text()
den=(root/'app/src/main/java/com/hippo/ehviewer/spider/SpiderDen.kt').read_text()
method=queen[queen.index('        internal fun shouldRetryTransfer('):queen.index('\n\n        private val TAG',queen.index('        internal fun shouldRetryTransfer('))]
start=queen.index('                        }.exceptionOrNull()?.let { failure ->')
end=queen.index('\n                    }\n                }\n            }.onFailure',start)
branch=queen[start:end].replace('                        }.exceptionOrNull()', '   }.exceptionOrNull()',1)
length=den[den.index('        private fun checkTransferLength('):den.index('\n\n        private val treeCommitLock',den.index('        private fun checkTransferLength('))]
code='''import com.sun.net.httpserver.HttpServer
import java.net.*
import java.io.*
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
class StatusCodeException(val responseCode:Int):Exception()
object ExceptionUtils { fun throwIfFatal(t:Throwable) {} }
@METHOD@
@LENGTH@
suspend fun transfer(base:String, scenario:String):Int {
 var forceHtml=false; var attempt=0
 repeat(2) { retries ->
  val attempts=if(retries==0) 2 else 1
  for(times in 0 until attempts) {
   runCatching {
    attempt++
    val path=when(scenario) { "expired" -> if(forceHtml) "ok" else "expired"; else -> scenario }
    val con=URL("$base/$path").openConnection() as HttpURLConnection
    con.connectTimeout=2000; con.readTimeout=2000
    try {
     val status=con.responseCode
     if(status!=200) throw StatusCodeException(status)
     val expected=con.contentLengthLong
     val received=con.inputStream.use { it.readBytes().size.toLong() }
     checkTransferLength(expected,received)
     return attempt
    } finally {con.disconnect()}
@BRANCH@
  }
 }
 error("no successful transfer")
}
fun main()=runBlocking {
 val partial=AtomicInteger(); val cancelled=AtomicInteger(); val expired=AtomicInteger(); val ok=AtomicInteger()
 val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
 fun body(exchange:com.sun.net.httpserver.HttpExchange,bytes:Int) {
  exchange.sendResponseHeaders(200,100)
  try { exchange.responseBody.use { it.write(ByteArray(bytes)) } } catch (_:IOException) { exchange.close() }
 }
 server.createContext("/partial") { body(it,if(partial.incrementAndGet()==1)40 else 100) }
 server.createContext("/cut") { cancelled.incrementAndGet(); body(it,40) }
 server.createContext("/expired") { expired.incrementAndGet(); it.sendResponseHeaders(403,-1); it.close() }
 server.createContext("/ok") { ok.incrementAndGet(); body(it,100) }
 server.start()
 try {
  val base="http://127.0.0.1:${server.address.port}"
  check(transfer(base,"partial")==2 && partial.get()==2)
  println("PASS: 40% disconnect retries and completes over real loopback HTTP")
  check(transfer(base,"expired")==2 && expired.get()==1 && ok.get()==1)
  println("PASS: expired URL retries via refreshed path using production branch")
  val job=launch(Dispatchers.IO) { transfer(base,"cut") }
  withTimeout(3000) { while(cancelled.get()==0) delay(10) }
  delay(100); job.cancelAndJoin(); delay(600)
  check(cancelled.get()==1) { "cancelled transfer retried after cancellation" }
  println("PASS: cancellation while waiting prevents a second HTTP request")
 } finally { server.stop(0) }
}
'''.replace('@METHOD@',method).replace('@LENGTH@',length).replace('@BRANCH@',branch)
with tempfile.TemporaryDirectory(prefix='zhviewer-download-retry-') as td:
 t=Path(td); (t/'Test.kt').write_text(code)
 subprocess.run(java+['-cp',':'.join(k),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-jvm-target','17','-no-stdlib','-no-reflect','-nowarn','-Xbackend-threads=1','-classpath',':'.join(cp),'-d',str(t/'classes'),str(t/'Test.kt')],check=True)
 subprocess.run(java+['-cp',str(t/'classes')+':'+':'.join(cp),'TestKt'],timeout=20,check=True)
