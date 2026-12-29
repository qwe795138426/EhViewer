import hashlib, os, pathlib, shlex, shutil, subprocess, sys, tempfile

if len(sys.argv) != 3:
    raise SystemExit('Usage: test-apk-signing.py ZH15_ARTIFACT_DIR ANDROID_SDK')
repo = pathlib.Path(__file__).resolve().parents[2]
artifact = pathlib.Path(sys.argv[1]).resolve()
sdk = pathlib.Path(sys.argv[2]).resolve()
tools = sdk / 'build-tools/37.0.0'
env = os.environ.copy()
env['PATH'] = str(pathlib.Path(env['JAVA_HOME']) / 'bin') + os.pathsep + env['PATH']
env['ANDROID_HOME'] = str(sdk)

def run(args, **kw):
    return subprocess.run([str(a) for a in args], env=env, text=True, capture_output=True, timeout=60, **kw)

with tempfile.TemporaryDirectory(prefix='zhviewer-script-test-') as tmp:
    tmp = pathlib.Path(tmp)
    password = tmp / 'pass'
    password.write_text('temporary-test-password\n')
    key = tmp / 'test.p12'
    result = run([env['JAVA_HOME']+'/bin/keytool', '-genkeypair', '-alias', 'zhviewer', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '1', '-dname', 'CN=Temporary Test', '-keystore', key, '-storetype', 'PKCS12', '-storepass:file', password, '-keypass:file', password, '-noprompt'])
    assert result.returncode == 0, result.stderr
    cert = subprocess.run([env['JAVA_HOME']+'/bin/keytool', '-exportcert', '-alias', 'zhviewer', '-keystore', str(key), '-storepass:file', str(password)], env=env, capture_output=True, timeout=30, check=True).stdout
    fingerprint = hashlib.sha256(cert).hexdigest()
    test_tools = tmp / 'scripts'
    shutil.copytree(repo / 'tools', test_tools)
    verifier = test_tools / 'verify-apk-properties.py'
    verifier_source = verifier.read_text()
    assert verifier_source.count('180036') == 1 and verifier_source.count('1.8.14-zh.21') == 1
    verifier.write_text(verifier_source.replace('180036', '180030').replace('1.8.14-zh.21', '1.8.14-zh.15'))
    sign = test_tools / 'sign-cloud-local.sh'
    sign_source = sign.read_text()
    expected_certificate = '2b873225555401aa25e183503971ba0c6c09a0ae59b142580642e0fe421c4a25'
    assert sign_source.count(expected_certificate) == 1
    sign.write_text(sign_source.replace(expected_certificate, fingerprint))
    out = tmp / 'signed'
    commit = '13c9ceb69ce14e8fea149a5da8bf93e7ea4664be'
    result = run(['bash', sign, artifact, out, key, password, commit])
    assert result.returncode == 0, result.stdout + result.stderr
    assert len(list(out.glob('*-signed.apk'))) == 4
    print('PASS: temporary-key full four-ABI signing and verification')
    verify = test_tools / 'verify-apk-properties.py'
    unsigned = artifact / 'zhviewer-arm64-v8a-unsigned-aligned.apk'
    signed = out / 'zhviewer-arm64-v8a-signed.apk'
    result = run(['python3', verify, signed, 'arm64-v8a', tools])
    assert result.returncode != 0, 'signed APK was accepted'
    print('PASS: signed APK rejected')
    fake = tmp / 'fake-tools'
    fake.mkdir()
    for name in ['zipalign', 'aapt']:
        (fake / name).symlink_to(tools / name)
    apksigner = fake / 'apksigner'
    for code, output, should_accept in [(1, 'DOES NOT VERIFY\nERROR: Missing META-INF/MANIFEST.MF', True), (127, 'java: command not found', False), (1, 'ERROR: failed to load signer', False), (1, 'DOES NOT VERIFY\nERROR: Missing META-INF/MANIFEST.MF\nERROR: extra failure', False), (0, '', False)]:
        apksigner.write_text('#!/bin/sh\nprintf "%s\\n" '+shlex.quote(output)+' >&2\nexit '+str(code)+'\n')
        apksigner.chmod(0o755)
        fixture = run([apksigner])
        assert fixture.returncode == code and fixture.stderr == output + '\n', 'incorrect diagnostic fixture'
        result = run(['python3', verify, unsigned, 'arm64-v8a', fake])
        assert (result.returncode == 0) == should_accept, (code, output, result.stdout, result.stderr)
    print('PASS: known unsigned diagnostic accepted; missing Java, unexpected/mixed diagnostics and signed result rejected')
    password.write_text('incorrect-temporary-password\n')
    result = run(['bash', sign, artifact, tmp / 'bad-password', key, password, commit])
    assert result.returncode != 0
    assert not list((tmp / 'bad-password').glob('*-signed.apk'))
    print('PASS: incorrect test password fails without signed APK or interactive prompt')
