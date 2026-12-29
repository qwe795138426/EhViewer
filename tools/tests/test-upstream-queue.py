from pathlib import Path
import os, subprocess, tempfile

root = Path(__file__).resolve().parents[2]
home = Path.home()
cache = home/'.gradle/caches/modules-2/files-2.1'
def dep(group, name, version):
    return str(next((cache/group/name/version).glob(f'*/{name}-{version}.jar')))
k = [dep('org.jetbrains.kotlin', 'kotlin-'+s, '2.3.21') for s in ('stdlib','compiler-embeddable','reflect','script-runtime','daemon-embeddable')]
k += [dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.10.2'),dep('org.jetbrains','annotations','23.0.0')]
cp = [k[0], dep('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.11.0'), dep('junit','junit','4.13.2'), dep('org.hamcrest','hamcrest-core','1.3')]
java = [str(Path(os.environ['JAVA_HOME'])/'bin/java'), '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Xms16m', '-Xmx192m']
with tempfile.TemporaryDirectory(prefix='zhviewer-upstream-queue-') as temp:
    temp=Path(temp)
    stub=temp/'SpiderQueen.kt'
    stub.write_text('package com.hippo.ehviewer.spider\nclass SpiderQueen { companion object { const val STATE_FAILED=3; const val STATE_FINISHED=2 } }\n')
    src=root/'app/src/main/java/com/hippo/ehviewer'
    files=[stub,src/'spider/PageFetchQueue.kt',src/'spider/DownloadWindow.kt',src/'gallery/ReadingWindow.kt',root/'app/src/androidTest/java/com/hippo/ehviewer/spider/PageFetchQueueTest.kt']
    subprocess.run(java+['-cp',':'.join(k),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-jvm-target','17','-no-stdlib','-no-reflect','-Xbackend-threads=1','-classpath',':'.join(cp),'-d',str(temp/'classes')]+list(map(str,files)),check=True)
    subprocess.run(java+['-cp',str(temp/'classes')+':'+':'.join(cp),'org.junit.runner.JUnitCore','com.hippo.ehviewer.spider.PageFetchQueueTest'],timeout=30,check=True)
