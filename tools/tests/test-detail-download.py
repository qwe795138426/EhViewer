"""#88: real scene methods + real coroutines, controlled local check, no Android runtime."""
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET

root = Path(os.environ.get('ZHVIEWER_TEST_ROOT', Path(__file__).resolve().parents[2])) / 'app/src/main'
scene = (root / 'java/com/hippo/ehviewer/ui/scene/GalleryDetailScene.kt').read_text()
reader = (root / 'java/com/hippo/ehviewer/ui/GalleryActivity.kt').read_text()
a = '{http://schemas.android.com/apk/res/android}'
layout = ET.parse(root / 'res/layout/scene_gallery_detail.xml')
failed = layout.find(f".//*[@{a}id='@+id/detail_failure']")
assert failed is not None, 'Retry-only failure screen: missing alternative for completed downloads (#88)'
for name in ('tip', 'open_download'):
    assert failed.find(f".//*[@{a}id='@+id/{name}']").get(a + 'minHeight') == '48dp'
assert 'ViewTransition(mainView, progressView, failure)' in scene
assert 'mOpenDownload = null' in scene
assert scene.count('updateFailedDownload()') >= 3
assert scene.index('if (v === mOpenDownload)') < scene.index('val galleryDetail = mGalleryDetail ?: return', scene.index('override fun onClick(v: View)'))
start = scene.index('    private fun failedDownload()')
action = scene[start:scene.index('    private fun updateDownloadState()', start)]
assert 'canStartLocalRead(info)' in action, 'A completed record alone still launches the reader (#88)'
for entry in ('override fun onPause()', 'override fun onDestroyView()', 'private fun adjustViewVisibility('):
    assert 'cancelLocalReadCheck()' in scene.split(entry, 1)[1].split('\n    }', 1)[0]
for folder in ('values', 'values-zh-rCN', 'values-zh-rTW', 'values-zh-rHK', 'values-ja'):
    assert ET.parse(root / 'res' / folder / 'strings.xml').find("string[@name='local_read_unavailable']").text
initial_page = reader[reader.index('        internal fun initialPage('):reader.index('        private val TAG = GalleryActivity')]
code = '''
import kotlinx.coroutines.*
class DownloadInfo(val gid: Long, var state: Int, var token: String? = "sample") {
    companion object { const val STATE_FINISH = 3 }
}
object EhDownloadManager {
    var record: DownloadInfo? = null
    fun getDownloadInfo(id: Long) = record
}
class Image { var recycled=false; fun recycle(){check(!recycled); recycled=true} }
object LocalReadTransfer {
    const val EXTRA="local_read_transfer"
    fun launch(info: DownloadInfo, page: Int, image: Image, start: (String) -> Unit):Boolean {
        check(!image.recycled); start("ticket"); image.recycle();return true
    }
}
class View { var isVisible = false; var isEnabled = true; val isShown get() = isVisible }
object GalleryActivity {
    const val ACTION_EH = "reader"; const val KEY_GALLERY_INFO = "gallery"; const val KEY_PAGE = "page"
''' + initial_page + '''
}
class Intent(ctx: Any, val target: Class<*>) {
    var action = ""
    var page = -1
    var transfer = ""
    fun putExtra(key:String,value:String){ check(key==LocalReadTransfer.EXTRA);transfer=value }
    lateinit var record: DownloadInfo
    fun putExtra(key: String, info: DownloadInfo) { check(key == "gallery"); record = info }
    fun putExtra(key: String, value: Int) { check(key == "page"); page = value }
}
object R { object string { const val local_read_unavailable = 88 } }
class Host { var isFinishing = false; var sceneCount = 2 }
class Scene(val lifecycleScope: CoroutineScope) {
    val viewLifecycleOwner = this
    var mainActivity: Host? = Host()
    var stackIndex = 1
    var isResumed = true
    var isStateSaved = false
    val STATE_FAILED = 3
    val LENGTH_LONG = 1
    var mState = 0
    var gid = 12L
    val button = View()
    var mOpenDownload: View? = button
    val started = mutableListOf<Intent>()
    fun startActivity(intent: Intent) { started += intent }
    fun requireContext() = Unit
    var tips = 0
    fun showTip(id: Int, duration: Int) { check(id == 88); tips++ }
    var barrier: CompletableDeferred<Unit>? = null
    var checks = 0
    var page: Int? = 2
    suspend fun canStartLocalRead(info: DownloadInfo, onVerified: (Int, Image) -> Boolean): Boolean {
        check(EhDownloadManager.record === info)
        checks++
        barrier?.await()
        val index = page ?: return false
        val image = Image(); if (!onVerified(index, image)) image.recycle(); check(image.recycled)
        return true
    }
''' + action + '''
    fun test() {
        for (state in -1..4) {
            mState = state
            for (id in listOf(-1L, 0L, 12L, 42L)) for (download in -1..4) {
                EhDownloadManager.record = DownloadInfo(id, download)
                updateFailedDownload()
                val eligible = state == STATE_FAILED && id == gid && download == DownloadInfo.STATE_FINISH
                check(button.isVisible == eligible)
                openFailedDownload()
                check(started.isNotEmpty() == eligible)
                if (eligible) {
                    val intent = started.single()
                    check(intent.action == "reader" && intent.target == GalleryActivity::class.java)
                    check(intent.record === EhDownloadManager.record && intent.transfer=="ticket")
                    check(GalleryActivity.initialPage(-1, intent.page, 8, 10) == 2)
                    started.clear()
                    cancelLocalReadCheck()
                }
            }
        }
        check(checks == 1)
        mState = STATE_FAILED
        for (replacement in listOf(null, DownloadInfo(gid, 1), DownloadInfo(42, 3))) {
            EhDownloadManager.record = DownloadInfo(gid, 3)
            updateFailedDownload()
            check(button.isVisible)
            EhDownloadManager.record = replacement
            openFailedDownload()
            check(!button.isVisible && started.isEmpty())
        }
        fun begin(): CompletableDeferred<Unit> {
            gid = 12L; mState = STATE_FAILED; isResumed = true; isStateSaved = false
            mainActivity = Host(); stackIndex = 1; mOpenDownload = button
            EhDownloadManager.record = DownloadInfo(gid, 3)
            updateFailedDownload()
            val gate = CompletableDeferred<Unit>(); barrier = gate
            val before = checks
            openFailedDownload(); openFailedDownload()
            check(!button.isEnabled && checks == before + 1 && started.isEmpty())
            return gate
        }
        for (stale in 0..11) {
            val gate = begin()
            when (stale) {
                0 -> mState = 1
                1 -> gid++
                2 -> EhDownloadManager.record = null
                3 -> EhDownloadManager.record = DownloadInfo(gid, 3)
                4 -> EhDownloadManager.record!!.state = 2
                5 -> EhDownloadManager.record!!.token = "other"
                6 -> stackIndex = 0
                7 -> isResumed = false
                8 -> mainActivity!!.isFinishing = true
                9 -> isStateSaved = true
                10 -> mOpenDownload = View()
                11 -> mainActivity = null
            }
            gate.complete(Unit)
            check(tips == 0 && started.isEmpty())
            mOpenDownload = button; cancelLocalReadCheck()
        }
        val old = begin(); cancelLocalReadCheck()
        val fresh = begin(); old.complete(Unit)
        check(!button.isEnabled && started.isEmpty())
        page = null; fresh.complete(Unit)
        check(button.isEnabled && button.isVisible && tips == 1 && started.isEmpty())
        page = 0; openFailedDownload()
        check(started.single().page == 0 && tips == 1)
        cancelLocalReadCheck(); mOpenDownload = null; updateFailedDownload()
        println("PASS: #88 actual scene branches + reader initialPage, 144 combinations, stale state/record/view/host, double tap, cancel, unreadable feedback, retry and pinned page zero")
    }
}
fun main() = runBlocking { Scene(CoroutineScope(coroutineContext + Dispatchers.Unconfined)).test() }
'''
cache = Path.home() / '.gradle/caches/modules-2/files-2.1'


def dep(group, name, version):
    return str(next((cache / group / name / version).glob(f'*/{name}-{version}.jar')))


jars = [dep('org.jetbrains.kotlin', 'kotlin-' + name, '2.3.21') for name in
        ('stdlib', 'compiler-embeddable', 'reflect', 'script-runtime', 'daemon-embeddable')]
jars += [dep('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.10.2'),
         dep('org.jetbrains', 'annotations', '23.0.0')]
java = [str(Path(os.environ['JAVA_HOME']) / 'bin/java'), '-XX:ActiveProcessorCount=1',
        '-XX:+UseSerialGC', '-Xms16m', '-Xmx192m']
with tempfile.TemporaryDirectory(prefix='zhviewer-detail-') as td:
    src = Path(td) / 'Test.kt'
    src.write_text(code)
    libs = jars[0] + ':' + jars[-2]
    subprocess.run(java + ['-cp', ':'.join(jars), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                           '-jvm-target', '17', '-no-stdlib', '-no-reflect', '-nowarn', '-Xbackend-threads=1',
                           '-classpath', libs, '-d', td, str(src)], check=True)
    subprocess.run(java + ['-cp', td + ':' + libs, 'TestKt'], check=True, timeout=20)
