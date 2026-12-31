"""Exercise the actual failed-detail action with synthetic download records; no Android runtime."""
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET

root = Path(os.environ.get('ZHVIEWER_TEST_ROOT', Path(__file__).resolve().parents[2])) / 'app/src/main'
scene = (root / 'java/com/hippo/ehviewer/ui/scene/GalleryDetailScene.kt').read_text()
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

code = '''
class DownloadInfo(val gid: Long, val state: Int) { companion object { const val STATE_FINISH = 3 } }
object EhDownloadManager {
    var record: DownloadInfo? = null
    fun getDownloadInfo(id: Long) = record
}
class Button { var isVisible = false }
object GalleryActivity { const val ACTION_EH = "reader"; const val KEY_GALLERY_INFO = "gallery" }
class Intent(ctx: Any, val target: Class<*>) {
    var action = ""
    lateinit var record: DownloadInfo
    fun putExtra(key: String, info: DownloadInfo) { check(key == "gallery"); record = info }
}
class Scene {
    val STATE_FAILED = 5
    var mState = 0
    var gid = 12L
    val button = Button()
    var mOpenDownload: Button? = button
    val started = mutableListOf<Intent>()
    fun startActivity(intent: Intent) { started += intent }
    fun requireContext() = Unit
''' + action + '''
    fun test() {
        for (state in listOf(0, 1, 2, 3, 4, STATE_FAILED)) {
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
                    check(intent.record === EhDownloadManager.record)
                    started.clear()
                }
            }
        }
        for (replacement in listOf(null, DownloadInfo(gid, 1), DownloadInfo(42, 3))) {
            EhDownloadManager.record = DownloadInfo(gid, 3)
            updateFailedDownload()
            check(button.isVisible)
            EhDownloadManager.record = replacement
            openFailedDownload()
            check(!button.isVisible && started.isEmpty())
        }
        mOpenDownload = null
        updateFailedDownload()
        println("PASS: #88 failure-only action, 144 combinations, stale/removal guards and reader intent")
    }
}
fun main() = Scene().test()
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
    subprocess.run(java + ['-cp', ':'.join(jars), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                           '-jvm-target', '17', '-no-stdlib', '-no-reflect', '-nowarn', '-Xbackend-threads=1',
                           '-classpath', jars[0], '-d', td, str(src)], check=True)
    subprocess.run(java + ['-cp', td + ':' + jars[0], 'TestKt'], check=True, timeout=20)
