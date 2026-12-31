"""Check the candidate's unsigned APK identity gate with synthetic tool outputs."""
from pathlib import Path
import os, subprocess, tempfile, zipfile

root = Path(__file__).resolve().parents[2]
with tempfile.TemporaryDirectory(prefix='zhviewer-apk-identity-') as directory:
    temp = Path(directory)
    apk = temp / 'fixture.apk'
    with zipfile.ZipFile(apk, 'w') as output:
        output.writestr('lib/arm64-v8a/libfixture.so', b'fixture')
    tools = temp / 'tools'
    tools.mkdir()
    scripts = {
        'zipalign': '#!/bin/sh\nexit 0\n',
        'apksigner': '#!/bin/sh\nprintf "%b" "$SYNTH_DIAGNOSTIC" >&2\nexit "$SYNTH_EXIT"\n',
        'aapt': '#!/bin/sh\nprintf "package: name=\047org.moedog.ehviewer\047 versionCode=\047%s\047 versionName=\047%s\047\\nnative-code: \047arm64-v8a\047\\n" "$SYNTH_VERSION_CODE" "$SYNTH_VERSION_NAME"\n',
    }
    for name, content in scripts.items():
        path = tools / name
        path.write_text(content)
        path.chmod(0o755)
    env = os.environ.copy()
    env.update(SYNTH_DIAGNOSTIC='DOES NOT VERIFY\\nERROR: Missing META-INF/MANIFEST.MF\\n', SYNTH_EXIT='1', SYNTH_VERSION_CODE='180038', SYNTH_VERSION_NAME='1.8.14-zh.23')
    def run(**changes):
        return subprocess.run(['python3', str(root/'tools/verify-apk-properties.py'), str(apk), 'arm64-v8a', str(tools)], env=env | changes, text=True, capture_output=True, timeout=10)
    assert run().returncode == 0
    assert run(SYNTH_VERSION_CODE='180037', SYNTH_VERSION_NAME='1.8.14-zh.22').returncode != 0
    assert run(SYNTH_VERSION_CODE='180037').returncode != 0
    assert run(SYNTH_VERSION_NAME='1.8.14-zh.22').returncode != 0
    assert run(SYNTH_DIAGNOSTIC='java: command not found\\n', SYNTH_EXIT='127').returncode != 0
    assert run(SYNTH_DIAGNOSTIC='DOES NOT VERIFY\\nERROR: Missing META-INF/MANIFEST.MF\\nERROR: extra failure\\n').returncode != 0
    assert run(SYNTH_EXIT='0').returncode != 0
    print('PASS: zh.23 identity accepted; zh.22, tool failure, mixed errors and signed result rejected (synthetic tools)')
