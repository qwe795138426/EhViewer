"""Exercise the production ProfileCheck with real OkHttp and a loopback HTTP fixture.

Requires JAVA_HOME, OKHTTP_JVM_JAR, OKHTTP_COROUTINES_JAR, OKHTTP_TLS_JAR
and OKIO_JVM_JAR.
The Kotlin compiler and coroutines are read from the local Gradle dependency cache.
No real account, remote endpoint, or persistent cookie database is used.
"""
from pathlib import Path
import os, subprocess, tempfile

root = Path(__file__).resolve().parents[2]
cache = Path.home() / '.gradle/caches/modules-2/files-2.1'
def dep(group, name, version):
    return str(next((cache / group / name / version).glob(f'*/{name}-{version}.jar')))
k = [dep('org.jetbrains.kotlin', 'kotlin-' + s, '2.3.21') for s in ('stdlib', 'compiler-embeddable', 'reflect', 'script-runtime', 'daemon-embeddable')]
k += [dep('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.10.2'), dep('org.jetbrains', 'annotations', '23.0.0')]
cp = [k[0], dep('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.11.0')]
cp += [os.environ[n] for n in ('OKHTTP_JVM_JAR', 'OKHTTP_COROUTINES_JAR', 'OKHTTP_TLS_JAR', 'OKIO_JVM_JAR')]
java = [str(Path(os.environ['JAVA_HOME']) / 'bin/java'), '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Xms16m', '-Xmx192m']
stubs = {
    'App.kt': '''package com.hippo.ehviewer
import okhttp3.OkHttpClient
class EhApplication { companion object { val nonCacheOkHttpClient = OkHttpClient() } }
''',
    'Client.kt': '''package com.hippo.ehviewer.client
import okhttp3.Request
object EhUrl { lateinit var URL_FORUMS: String }
class EhRequestBuilder(url: String, referer: String?) {
 private val builder = Request.Builder().url(url)
 init { if (referer != null) builder.header("Referer", referer) }
 fun build(): Request = builder.build()
}
''',
    'Parsers.kt': '''package com.hippo.ehviewer.client.parser
object ForumsParser { fun parse(body: String) = body }
object ProfileParser { data class Result(val displayName: String?); fun parse(body: String) = Result(body) }
''',
    'Exceptions.kt': '''package com.hippo.ehviewer.client.exception
class NotLoggedInException : Exception()
''',
    'Status.kt': '''package com.hippo.network
class StatusCodeException(val code: Int) : Exception()
''',
    'Test.kt': '''package com.hippo.ehviewer.client
import com.hippo.ehviewer.client.exception.NotLoggedInException
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsServer
import com.sun.net.httpserver.HttpsConfigurator
import java.security.KeyStore
import java.security.SecureRandom
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import okhttp3.tls.HeldCertificate
import okhttp3.tls.HandshakeCertificates
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

fun main() = runBlocking {
 val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
 val mode = AtomicInteger(0); val requests = AtomicInteger(0); val received = mutableListOf<String>()
 server.createContext("/") { exchange ->
  requests.incrementAndGet(); received.add(exchange.requestHeaders.getFirst("Cookie") ?: "")
  val status = when (mode.get()) { 1 -> 503; 2 -> 302; else -> 200 }
  val body = if (exchange.requestURI.path == "/") {
   if (mode.get() == 3) "/profile?showuser=999" else "/profile?showuser=7"
  } else "Synthetic User"
  if (status == 302) exchange.responseHeaders.add("Location", "/profile?showuser=7")
  val bytes = body.toByteArray(); exchange.sendResponseHeaders(status, bytes.size.toLong())
  exchange.responseBody.use { it.write(bytes) }
 }
 server.start()
 try {
  EhUrl.URL_FORUMS = "http://127.0.0.1:${server.address.port}/"
  var liveReads = 0; var liveWrites = 0; var liveInterceptions = 0; var commits = 0
  val live = object : CookieJar {
   override fun loadForRequest(url: HttpUrl): List<Cookie> { liveReads++; return emptyList() }
   override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { liveWrites++ }
  }
  val base = OkHttpClient.Builder().cookieJar(live).addInterceptor { chain -> liveInterceptions++; chain.proceed(chain.request()) }.build()
  val candidate = listOf("ipb_member_id", "ipb_pass_hash").map { Cookie.Builder().name(it).value("SYNTHETIC").hostOnlyDomain("127.0.0.1").path("/").build() }
  val isolated = ProfileCheck.isolatedClient(candidate, base)
  check(isolated.cookieJar.loadForRequest(EhUrl.URL_FORUMS.toHttpUrl()).size == 2)
  val otherPort = if (server.address.port == 65535) 65534 else server.address.port + 1
  check(isolated.cookieJar.loadForRequest("http://127.0.0.1:$otherPort/".toHttpUrl()).isEmpty())
  isolated.cookieJar.saveFromResponse(EhUrl.URL_FORUMS.toHttpUrl(), candidate)
  suspend fun verify() = ProfileCheck.verifyAndCommit(isolated, { ProfileCheck.verify(it, "7") }) { commits++ }
  verify()
  check(commits == 1 && requests.get() == 2 && received.all { "ipb_member_id=SYNTHETIC" in it && "ipb_pass_hash=SYNTHETIC" in it })
  check(liveReads == 0 && liveWrites == 0 && liveInterceptions == 0)
  mode.set(1); val unavailable = runCatching { verify() }.exceptionOrNull()
  check(unavailable is com.hippo.network.StatusCodeException && unavailable.code == 503 && commits == 1)
  val beforeRedirect = requests.get(); mode.set(2)
  val redirect = runCatching { verify() }.exceptionOrNull()
  check(redirect is com.hippo.network.StatusCodeException && redirect.code == 302 && requests.get() == beforeRedirect + 1 && commits == 1)
  mode.set(3); check(runCatching { verify() }.exceptionOrNull() is NotLoggedInException && commits == 1)
  val cancelled = runCatching { withContext(Job()) { ProfileCheck.verifyAndCommit(isolated, {
   currentCoroutineContext().cancel(); com.hippo.ehviewer.client.parser.ProfileParser.Result("Synthetic User")
  }) { commits++ } } }
  check(cancelled.exceptionOrNull() is CancellationException && commits == 1)
  check(liveReads == 0 && liveWrites == 0 && liveInterceptions == 0)
  val serverCert = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
  val keyPassword = "fixture-only".toCharArray()
  val keys = KeyStore.getInstance("PKCS12").apply {
   load(null, null); setKeyEntry("fixture", serverCert.keyPair.private, keyPassword, arrayOf(serverCert.certificate))
  }
  val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, keyPassword) }
  val sslContext = SSLContext.getInstance("TLS").apply { init(keyManagers.keyManagers, null, SecureRandom()) }
  val tlsServer = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
  tlsServer.httpsConfigurator = HttpsConfigurator(sslContext)
  tlsServer.createContext("/") { exchange ->
   val bytes = "fixture-tls".toByteArray(); exchange.sendResponseHeaders(200, bytes.size.toLong())
   exchange.responseBody.use { it.write(bytes) }
  }
  tlsServer.start()
  try {
   val url = "https://127.0.0.1:${tlsServer.address.port}/"
   val trust = HandshakeCertificates.Builder().addTrustedCertificate(serverCert.certificate).build()
   val tlsClient = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
   val request = okhttp3.Request.Builder().url(url).build()
   tlsClient.newCall(request).execute().use { check(it.isSuccessful && it.body.string() == "fixture-tls") }
   check(runCatching { base.newCall(request).execute().close() }.exceptionOrNull() is javax.net.ssl.SSLHandshakeException)
   val wrongHost = okhttp3.Request.Builder().url("https://wrong.invalid:${tlsServer.address.port}/").build()
   val wrongHostClient = tlsClient.newBuilder().dns { listOf(java.net.InetAddress.getByName("127.0.0.1")) }.build()
   check(runCatching { wrongHostClient.newCall(wrongHost).execute().close() }.exceptionOrNull() is javax.net.ssl.SSLPeerUnverifiedException)
   tlsClient.dispatcher.executorService.shutdown(); tlsClient.connectionPool.evictAll()
  } finally { tlsServer.stop(0) }
  println("PASS: real OkHttp 5.5.1 loopback login, cookie isolation, HTTP failures, cancellation, trusted TLS, untrusted TLS and hostname rejection")
  isolated.dispatcher.executorService.shutdown(); isolated.connectionPool.evictAll()
  base.dispatcher.executorService.shutdown(); base.connectionPool.evictAll()
 } finally { server.stop(0) }
}
''',
}
with tempfile.TemporaryDirectory(prefix='zhviewer-okhttp-profile-') as d:
    d = Path(d)
    files = []
    for name, content in stubs.items():
        f = d / name
        f.write_text(content)
        files.append(f)
    files.append(root / 'app/src/main/java/com/hippo/ehviewer/client/ProfileCheck.kt')
    subprocess.run(java + ['-cp', ':'.join(k), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-jvm-target', '21', '-no-stdlib', '-no-reflect', '-nowarn', '-Xbackend-threads=1', '-classpath', ':'.join(cp), '-d', str(d / 'classes')] + list(map(str, files)), timeout=40, check=True)
    subprocess.run(java + ['-cp', str(d / 'classes') + ':' + ':'.join(cp), 'com.hippo.ehviewer.client.TestKt'], timeout=20, check=True)
