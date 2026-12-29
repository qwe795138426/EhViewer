"""Run against the offline Android 11 zhviewer_test AVD with the debug APK installed."""
import re
import subprocess
import sys
import time
from pathlib import Path


package = "org.moedog.ehviewer.debug"
component = package + "/com.hippo.ehviewer.ui.MainActivity"
directory = Path(sys.argv[1])
directory.mkdir(parents=True, exist_ok=True)


def adb(*args):
    return subprocess.check_output(["adb", "-s", "emulator-5586", *args], timeout=20)


def shell(command):
    return adb("shell", command).decode().strip()


def offline():
    assert adb("emu", "avd", "name").decode().splitlines()[0] == "zhviewer_test"
    assert shell("getprop ro.build.version.release") == "11"
    assert shell("cmd connectivity airplane-mode") == "enabled"
    assert "Active default network: none" in shell("dumpsys connectivity")


def pid():
    return shell(f"pidof {package} || true")


def log(process):
    return adb("logcat", "-d", "--pid=" + process, "-s", "ListProbe:I").decode()


def marker(phase):
    shell(f"run-as {package} sh -c 'echo {phase} > cache/zh-recovery'")


def foreground():
    return next(line for line in shell("dumpsys activity activities").splitlines() if "mResumedActivity" in line)


def inspect(phase, expected, task=None):
    time.sleep(3)
    process = pid()
    assert process.isdigit()
    active = foreground()
    assert component in active
    current = re.search(r" t(\d+)", active)[1]
    assert task is None or task == current
    events = log(process)
    full_log = adb("logcat", "-d", "--pid=" + process)
    assert b"synthetic-probe-6831" not in full_log and b"probe-only-row-" not in full_log
    print(f"PID {process}: 0 keyword or row marker matches in logcat")
    print(events, flush=True)
    assert f"create phase={phase} task={current} saved={str(phase != 'seed').lower()}" in events
    assert "queryAndFilters=false" not in events
    assert re.findall(r"cursor=([\w-]+)", events) == expected
    anchor = re.findall(r"display .*? pos=(-?\d+) gid=(\w+) top=(-?\w+)", events)[-1]
    (directory / (phase + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))
    return current, process, anchor


def background(task, process, phase):
    offline()
    before = log(process).count("containsRows=")
    shell("input keyevent HOME")
    time.sleep(1.3)
    assert component not in foreground()
    assert f"{component} t{task}" in shell("dumpsys activity activities")
    events = log(process)
    assert events.count("containsRows=") > before
    saved = [line for line in events.splitlines() if "containsRows=" in line][-1]
    print(saved, flush=True)
    assert "containsRows=false queryInTask=true" in saved and int(re.search(r"bytes=(\d+)", saved)[1]) < 65536
    assert pid() == process
    if phase:
        marker(phase)
        shell("am kill " + package)
        for _ in range(25):
            if not pid():
                break
            time.sleep(.2)
        assert not pid()
        print(f"task={task} HOME, am kill, PID {process} absent, restore {phase} via Recents", flush=True)
    else:
        print(f"task={task} HOME, no kill, ordinary return via Recents", flush=True)
    shell("input keyevent KEYCODE_APP_SWITCH")
    time.sleep(1.3)
    shell("input tap 540 1030")


def run():
    offline()
    assert "1080x2280" in shell("wm size") and "Override" not in shell("wm size")
    assert not shell(f"run-as {package} sh -c 'if test -e cache/zh-recovery; then echo busy; fi'")
    assert not pid(), "Start with the debug process stopped"
    print("synthetic query fixture 6831, watched, manga, rating >=4, pages 8..55, airplane mode, no active network")
    try:
        marker("seed")
        shell(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {component}")
        seed = ["next-900", "next-800"]
        task, process, original = inspect("seed", seed)
        assert original[1] == "9928"
        background(task, process, None)
        _, same_pid, anchor = inspect("seed", seed, task)
        assert same_pid == process and anchor == original
        for phase, cursors in [("hold", ["next-800"]), ("same", ["next-800"]),
                               ("move", ["next-800", "prev-900"]), ("missing", ["prev-900"]),
                               ("empty", ["prev-900", "first"])]:
            background(task, process, phase)
            _, new_pid, anchor = inspect(phase, cursors, task)
            assert new_pid != process
            process = new_pid
            if phase in ("same", "move"):
                assert anchor[1:] == original[1:], (anchor, original)
            elif phase == "missing":
                assert anchor[:2] == ("0", "9929")
            else:
                assert anchor[1] == "null"
        prefs = shell(f"run-as {package} sh -c 'grep -l synthetic-probe-6831 shared_prefs/*.xml || true'")
        assert not prefs
        print("PASS original task preserved, anchor restored, no fixture keyword in preferences")
    finally:
        shell("am force-stop " + package)
        shell(f"run-as {package} rm -f cache/zh-recovery")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Assertions must be enabled")
    run()
