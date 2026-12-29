from pathlib import Path
import os, subprocess, tempfile, xml.etree.ElementTree as ET, zipfile

root = Path(__file__).resolve().parents[2]
home = Path.home()
res = root/'app/src/main/res'
def dimen(folder, name):
    return ET.parse(res/folder/'dimens.xml').find(f"dimen[@name='{name}']").text
assert dimen('values', 'gallery_search_bar_margin_h') == '7dp'
assert dimen('values-sw600dp', 'gallery_search_bar_margin_h') == '20dp'
assert dimen('values-sw720dp-land', 'gallery_search_bar_margin_h') == '76dp'
assert dimen('values', 'book_gutter') == '3dp'
assert dimen('values', 'gallery_list_interval') == '0dp'
assert dimen('values-sw600dp', 'gallery_list_interval') == '4dp'
assert dimen('values', 'gallery_grid_interval') == '0dp'
cache = home/'.gradle/caches/modules-2/files-2.1'
def dep(group,name,version):
    return str(next((cache/group/name/version).glob(f'*/{name}-{version}.jar')))
k = [dep('org.jetbrains.kotlin','kotlin-'+s,'2.3.21') for s in ['stdlib','compiler-embeddable','reflect','script-runtime','daemon-embeddable']]
k += [dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.8.1'), dep('org.jetbrains','annotations','23.0.0')]
jdk = Path(os.environ['JAVA_HOME'])
sdk = Path(os.environ['ANDROID_HOME'])
java = [str(jdk/'bin/java'),'-XX:ActiveProcessorCount=1','-XX:+UseSerialGC','-Xms16m','-Xmx192m','-XX:MaxMetaspaceSize=128m']
with tempfile.TemporaryDirectory(prefix='zhviewer-spacing-check-') as path:
    p=Path(path)
    (p/'Resources.kt').write_text('''package android.content.res
class Resources(private val values: Map<Int, Int>) { fun getDimensionPixelSize(id: Int): Int = values.getValue(id) }
''')
    (p/'RecyclerView.kt').write_text('''package androidx.recyclerview.widget
class RecyclerView(var paddingLeft: Int, var paddingTop: Int, var paddingRight: Int, var paddingBottom: Int) {
 var insetHelper: Boolean = false
 var baseLeft = paddingLeft; var baseTop = paddingTop; var baseRight = paddingRight; var baseBottom = paddingBottom
 var currentInset: Int? = null
 fun setPadding(left: Int, top: Int, right: Int, bottom: Int) { paddingLeft = left; paddingTop = top; paddingRight = right; paddingBottom = bottom }
 fun dispatchInset(bottom: Int) { currentInset = bottom; setPadding(baseLeft, baseTop, baseRight, baseBottom + bottom) }
}
''')
    (p/'Insets.kt').write_text('''package rikka.insets
import androidx.recyclerview.widget.RecyclerView
val RecyclerView.windowInsetsHelper: Boolean? get() = if (insetHelper) true else null
val RecyclerView.initialPaddingTop: Int get() = baseTop
val RecyclerView.initialPaddingBottom: Int get() = baseBottom
fun RecyclerView.setInitialPadding(left: Int, top: Int, right: Int, bottom: Int) {
 baseLeft = left; baseTop = top; baseRight = right; baseBottom = bottom
 currentInset?.let { dispatchInset(it) }
}
''')
    (p/'R.kt').write_text('''package com.hippo.ehviewer
object R { object dimen { const val gallery_search_bar_margin_h = 1; const val book_gutter = 2 } }
''')
    (p/'Test.kt').write_text('''package com.hippo.ehviewer.ui.scene
import android.content.res.Resources
import androidx.recyclerview.widget.RecyclerView
import com.hippo.ehviewer.R
import kotlin.math.roundToInt
fun main() {
 var checks = 0
 for (density in listOf(1f, 1.5f, 2.625f, 3.5f)) {
  for ((searchDp, listIntervalDp) in listOf(7 to 0, 20 to 4, 76 to 4)) {
   val search = (searchDp * density).roundToInt()
   val gutter = (3 * density).roundToInt()
   val resources = Resources(mapOf(R.dimen.gallery_search_bar_margin_h to search, R.dimen.book_gutter to gutter))
   val view = RecyclerView(4, 81, 4, 37)
   for (intervalDp in listOf(listIntervalDp, 0, listIntervalDp, 0)) {
    val interval = (intervalDp * density).toInt()
    view.alignGalleryEdges(resources, interval)
    check(view.paddingLeft == view.paddingRight)
    check(view.paddingLeft + gutter + interval / 2 == search)
    check(view.paddingTop == 81 && view.paddingBottom == 37)
    checks += 4
   }
  }
 }
 val v = RecyclerView(0, 7, 0, 11)
 v.alignGalleryEdges(Resources(mapOf(1 to 1, 2 to 8)), 4)
 check(v.paddingLeft == 0 && v.paddingTop == 7 && v.paddingBottom == 11)
 val download = RecyclerView(4, 5, 4, 6).apply { insetHelper = true; dispatchInset(24) }
 val wide = Resources(mapOf(1 to 20, 2 to 3))
 download.alignGalleryEdges(wide, 4)
 check(download.paddingLeft == 15 && download.paddingTop == 5 && download.paddingBottom == 30)
 download.dispatchInset(31)
 check(download.paddingLeft == 15 && download.paddingRight == 15 && download.paddingTop == 5 && download.paddingBottom == 37)
 download.alignGalleryEdges(wide, 4)
 download.dispatchInset(24)
 check(download.paddingLeft == 15 && download.paddingBottom == 30)
 println("PASS: $checks geometry assertions, negative clamp and repeated inset dispatch on actual Kotlin helper")
}
''')
    source=root/'app/src/main/java/com/hippo/ehviewer/ui/scene/GallerySpacing.kt'
    files=[p/'Resources.kt',p/'RecyclerView.kt',p/'Insets.kt',p/'R.kt',p/'Test.kt',source]
    subprocess.run(java+['-cp',':'.join(k),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-nowarn','-Xbackend-threads=1','-classpath',k[0],'-d',str(p/'classes')]+list(map(str,files)),check=True)
    subprocess.run(java+['-cp',str(p/'classes')+':'+k[0],'com.hippo.ehviewer.ui.scene.TestKt'],check=True)
    deps = [
        next((cache/'androidx.recyclerview/recyclerview/1.4.0').glob('*/*.aar')),
        next((cache/'androidx.core/core/1.18.0').glob('*/*.aar')),
        next((cache/'dev.rikka.rikkax.insets/insets/1.3.0').glob('*/*-release.aar')),
    ]
    jars=[]
    for idx, aar in enumerate(deps):
        jar=p/f'dep{idx}.jar'
        with zipfile.ZipFile(aar) as z: jar.write_bytes(z.read('classes.jar'))
        jars.append(str(jar))
    jars += [str(sdk/'platforms/android-37.2/android.jar')]
    subprocess.run(java+['-cp',':'.join(k),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-nowarn','-Xbackend-threads=1','-classpath',':'.join([k[0]]+jars),'-d',str(p/'real-api-classes'),str(p/'R.kt'),str(source)],check=True)
    print('PASS: actual helper compiles against Android, RecyclerView and Rikka insets APIs')
