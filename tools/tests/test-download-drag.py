"""Run the scene's Kotlin drag callback against generated rows, not an Android layout."""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(os.environ.get('ZHVIEWER_TEST_ROOT', Path(__file__).resolve().parents[2]))
source = (root / 'app/src/main/java/com/hippo/ehviewer/ui/scene/DownloadsScene.kt').read_text()
start = source.index('    private inner class DownloadItemTouchHelperCallback')
callback = source[start:source.index('\n    companion object', start)]
cache = Path.home() / '.gradle/caches/modules-2/files-2.1'


def dep(group, name, version):
    return str(next((cache/group/name/version).glob(f'*/{name}-{version}.jar')))


jars = [dep('org.jetbrains.kotlin', 'kotlin-'+name, '2.3.21') for name in
        ('stdlib', 'compiler-embeddable', 'reflect', 'script-runtime', 'daemon-embeddable')]
jars += [dep('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.10.2'),
         dep('org.jetbrains', 'annotations', '23.0.0')]
java = [str(Path(os.environ['JAVA_HOME'])/'bin/java'), '-XX:ActiveProcessorCount=1',
        '-XX:+UseSerialGC', '-Xms16m', '-Xmx192m']
code = '''import kotlin.math.abs
class Row(val gid: Long)
class RecyclerView {
    class ViewHolder(val bindingAdapterPosition: Int, val itemView: Any = Any())
    var first: Any? = null
    val layoutManager get() = this
    fun getChildAt(i: Int): Any? { check(i == 0); return first }
    var up = true
    fun canScrollVertically(d: Int): Boolean { check(d == -1); return up }
    var context = 2f
    var isInCustomChoice = false
    val moves = mutableListOf<Pair<Int, Int>>()
    fun notifyItemMoved(a: Int, b: Int) { moves.add(a to b) }
}
object LayoutUtils { fun dp2pix(density: Float, dp: Float) = (dp*density + .5f).toInt() }
object ItemTouchHelper {
    const val UP = 1; const val DOWN = 2
    abstract class Callback {
        fun makeMovementFlags(drag: Int, swipe: Int) = drag
        abstract fun getMovementFlags(r: RecyclerView, h: RecyclerView.ViewHolder): Int
        abstract fun isLongPressDragEnabled(): Boolean
        // RecyclerView 1.4.0 allows all candidates by default. Do not simulate its speed curve.
        open fun canDropOver(r: RecyclerView, h: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder) = true
        open fun interpolateOutOfBoundsScroll(r: RecyclerView, s: Int, o: Int, v: Int, ms: Long): Int = error("inherited interpolation")
        abstract fun onMove(r: RecyclerView, h: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean
        abstract fun onSwiped(h: RecyclerView.ViewHolder, d: Int)
    }
}
object R { object string { const val default_download_label_name = "default" } }
object DownloadManager {
    val moves = mutableListOf<Pair<Int, Int>>()
    fun moveDownload(a: Int, b: Int) { moves.add(a to b) }
    fun moveDownload(label: String?, a: Int, b: Int): Unit = error("unexpected label")
}
class Scene {
    val r = RecyclerView(); val mRecyclerView = r; val mAdapter = r
    var filtered = false; var mSort = 0; val mLabel: String? = null
    fun getString(s: String) = s
    val rows = MutableList(24) { Row(1000L + it) }; val mList: MutableList<Row>? = rows
    val rowStates = rows.map { it.gid }.toMutableList()
    val rowByGid = rowStates.withIndex().associate { it.value to it.index }.toMutableMap()
''' + callback + '''
    fun run() {
        val cb = DownloadItemTouchHelperCallback()
        val h = List(rows.size) { RecyclerView.ViewHolder(it) }
        fun drag(from: Int, to: Int) = cb.canDropOver(r,h[from],h[to]) && cb.onMove(r,h[from],h[to])
        fun verify() {
            check(rows.map { it.gid } == rowStates && rows.indices.all { rowByGid[rows[it].gid] == it })
            check(r.moves == DownloadManager.moves)
        }
        r.first = h[8].itemView
        val moved = drag(11,8)
        println("up 11->8 while scrollable: moved=$moved, row[8]=${rows[8].gid}, notifications=${r.moves}")
        check(!moved && rows[8].gid == 1008L && r.moves.isEmpty()); verify()
        r.first = h[7].itemView
        check(!drag(11,7) && drag(11,8)); verify()
        check(rows[8].gid == 1011L)
        r.first = h[0].itemView; r.up = false
        check(drag(8,0) && rows.first().gid == 1011L); verify()
        check(drag(0,3)); verify()
        check(r.moves == listOf(11 to 8, 8 to 0, 0 to 3))
        // Aborted candidate selection: no onMove; next gesture recomputes the anchor.
        r.up = true; r.first = h[4].itemView
        check(cb.canDropOver(r,h[9],h[5]))
        r.first = h[5].itemView; check(!drag(9,5))
        filtered = true; check(!drag(9,6)); filtered = false
        mSort = 1; check(!drag(9,6)); mSort = 0
        r.isInCustomChoice = true; check(!drag(9,6)); r.isInCustomChoice = false
        check(!cb.moveItem(-1,0) && !cb.moveItem(3,3))
        r.first = null; rows.clear(); rowStates.clear(); rowByGid.clear()
        check(!drag(1,0) && r.moves.size == 3); verify()
        fun edge(out: Int, ms: Long = 0, size: Int = 100) = cb.interpolateOutOfBoundsScroll(r,size,out,900,ms)
        check(edge(0) == 0 && edge(-1, size=0) == 0)
        check(edge(-1) == -1 && edge(1) == 4 && edge(-100,2000) == -18 && edge(150,5000) == 18)
        for (d in listOf(-1,1)) for (i in 1..150) {
            check(d*edge(d*i) > 0 && abs(edge(d*i)) <= abs(edge(d*i,2000)))
            check(abs(edge(d*i)) >= abs(edge(d*(i-1))))
        }
        println("PASS: changing anchor, top, down, aborted candidate, guards, empty, edge interpolation")
    }
}
fun main() = Scene().run()
'''
with tempfile.TemporaryDirectory(prefix='zhviewer-drag-') as td:
    src = Path(td)/'Test.kt'
    src.write_text(code)
    subprocess.run(java + ['-cp', ':'.join(jars), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                           '-jvm-target', '17', '-no-stdlib', '-no-reflect', '-nowarn', '-Xbackend-threads=1',
                           '-classpath', jars[0], '-d', td, str(src)], check=True)
    subprocess.run(java + ['-cp', td+':'+jars[0], 'TestKt'], check=True, timeout=20)
