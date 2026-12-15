#!/usr/bin/env python3
"""Build, verify and package XingRui Manager with the existing local signing identity."""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODULE = ROOT / 'apps/xingrui-manager'

def run(command, env=None):
    subprocess.run([str(arg) for arg in command], cwd=ROOT, env=env, check=True)

def version():
    config = (MODULE / 'build.gradle.kts').read_text(encoding='utf-8')
    return re.search(r'versionName = "([^\"]+)"', config).group(1), int(re.search(r'versionCode = (\d+)', config).group(1))

def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--platform', action='store_true', help='also use local platform.*; never changes system UID')
    parser.add_argument('--platform-only', action='store_true', help='build only the platform-signed APK; do not require or emit the standard keystore APK')
    parser.add_argument('--skip-checks', action='store_true', help='only after checks on these exact sources')
    args = parser.parse_args()
    if args.platform_only: args.platform = True
    env = os.environ.copy()
    bundled_jdk = ROOT / '.tools/jdk/jdk-17.0.21+9'
    if not env.get('JAVA_HOME') and bundled_jdk.is_dir(): env['JAVA_HOME'] = str(bundled_jdk)
    sdk = Path(env.get('ANDROID_HOME') or env.get('ANDROID_SDK_ROOT') or ROOT / '.tools/sdk')
    if not sdk.exists(): raise SystemExit('Set ANDROID_HOME to Android SDK API35 and Build Tools34+.')
    if not env.get('JAVA_HOME'): raise SystemExit('Set JAVA_HOME to JDK17.')
    env['ANDROID_HOME'] = str(sdk)
    local_state = ROOT / '.tmp/build-state'
    local_state.mkdir(parents=True, exist_ok=True)
    env.setdefault('ANDROID_USER_HOME', str(ROOT / '.tools/android-home'))
    env.setdefault('GRADLE_USER_HOME', str(ROOT / '.tools/gradle-home'))
    env['TEMP'] = env['TMP'] = str(local_state)
    java = Path(env['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
    build_tools = sorted((p for p in (sdk/'build-tools').iterdir() if (p/'lib/apksigner.jar').is_file()),
                         key=lambda p: tuple(int(x) for x in re.findall(r'\d+', p.name)))
    if not build_tools: raise SystemExit('Install Android SDK Build Tools34+.')
    signer = build_tools[-1] / 'lib/apksigner.jar'
    key = Path(env.get('XR_KEYSTORE', ROOT/'keystore/xingrui.jks'))
    if not args.platform_only:
        if not key.is_file(): raise SystemExit('XR_KEYSTORE must name the existing keystore. No new identity is generated.')
        if not env.get('XR_KEYSTORE_PASSWORD'): raise SystemExit('Set XR_KEYSTORE_PASSWORD without committing it.')
        env.setdefault('XR_KEY_PASSWORD', env['XR_KEYSTORE_PASSWORD'])
    tasks = [':xingrui-manager:assembleRelease']
    if not args.skip_checks: tasks += [':xingrui-manager:testDebugUnitTest', ':xingrui-manager:lintDebug']
    wrapper = Path(env.get('XR_GRADLE', ROOT/('gradlew.bat' if os.name=='nt' else 'gradlew')))
    command = ['cmd','/d','/c',str(wrapper)] if os.name=='nt' else [str(wrapper)]
    run(command + tasks + ['--console=plain', '-Djava.io.tmpdir='+str(local_state),
        '-Duser.home='+str(ROOT/'.tmp/java-home'), '-Pkotlin.compiler.execution.strategy=in-process'], env)
    unsigned = MODULE/'build/outputs/apk/release/xingrui-manager-release-unsigned.apk'
    if not unsigned.is_file(): raise SystemExit('Release APK missing after Gradle build.')
    out = ROOT/'dist'
    out.mkdir(exist_ok=True)
    name, code = version()
    # A fresh staging directory and an explicit manifest prevent old optional APKs leaking into this release.
    with tempfile.TemporaryDirectory(prefix=f'.xingrui-{name}-', dir=out) as staging:
        package_dir = Path(staging)
        artifacts = []
        if not args.platform_only:
            standard = package_dir/'xingrui-manager.apk'
            run([java,'-jar',signer,'sign','--ks',key,'--ks-key-alias',env.get('XR_KEY_ALIAS','xingrui'),
                 '--ks-pass','env:XR_KEYSTORE_PASSWORD','--key-pass','env:XR_KEY_PASSWORD',
                 '--min-sdk-version','26','--out',standard,unsigned],env)
            artifacts.append(standard)
        if args.platform:
            pk8 = Path(env.get('XR_PLATFORM_KEY', ROOT/'keystore/platform.pk8'))
            pem = Path(env.get('XR_PLATFORM_CERT', ROOT/'keystore/platform.x509.pem'))
            if not pk8.is_file() or not pem.is_file(): raise SystemExit('--platform requires local key and certificate.')
            platform = package_dir/'xingrui-manager-system.apk'
            run([java,'-jar',signer,'sign','--key',pk8,'--cert',pem,'--min-sdk-version','26','--out',platform,unsigned],env)
            artifacts.append(platform)
        certs = {}
        for apk in artifacts:
            result = subprocess.run([str(java),'-jar',str(signer),'verify','--verbose','--print-certs',str(apk)],
                cwd=ROOT,env=env,check=True,capture_output=True,text=True,encoding='utf-8',errors='replace')
            print(result.stdout)
            match = re.search(
                r'(?:Signer #1:?\s+certificate SHA-256 digest:|V\d+(?:\.\d+)? Signer:\s+certificate SHA-256 digest:)\s*([0-9a-fA-F]+)',
                result.stdout,
            )
            if not match:
                raise SystemExit(f'Could not read signer certificate SHA-256 digest for {apk.name}.')
            certs[apk.name] = match.group(1).lower()
        source = MODULE/'build/generated/corresponding-source/res/raw/source.zip'
        if not source.is_file(): raise SystemExit('Corresponding-source archive missing.')
        files = list(artifacts)
        for original, filename in [(source,'source.zip')] + [(ROOT/f,f) for f in ('LICENSE','NOTICE','README.md')] + [(ROOT/f'docs/RELEASE-{name}.md','RELEASE-NOTES.md')]:
            target = package_dir/filename
            shutil.copy2(original,target)
            files.append(target)
        revision = subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
        dirty = bool(subprocess.check_output(['git','status','--porcelain'],cwd=ROOT,text=True).strip())
        info = {'versionName':name,'versionCode':code,'revision':revision,'dirty':dirty,'minSdk':26,'targetSdk':29,'compileSdk':35,
            'stack':'Kotlin 2.0.21 / Jetpack Compose / AndroidX Lifecycle / Navigation','certificateSHA256':certs,
            'sha256':{f.name:sha256(f) for f in artifacts},'sourceSHA256':sha256(source),'license':'AGPL-3.0'}
        metadata = package_dir/'build-info.json'
        metadata.write_text(json.dumps(info,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        files.append(metadata)
        checksums = package_dir/'SHA256SUMS.txt'
        checksums.write_text(''.join(f'{sha256(f)}  {f.name}\n' for f in sorted(files)),encoding='utf-8')
        files.append(checksums)
        archive = out/f'xingrui-manager-{name}.zip'
        pending = package_dir/'release.zip'
        with zipfile.ZipFile(pending,'w',zipfile.ZIP_DEFLATED) as z:
            for file in sorted(files): z.write(file,f'xingrui-manager-{name}/{file.name}')
        pending.replace(archive)
        for apk in artifacts: shutil.copy2(apk,out/apk.name)
        if args.platform_only:
            shutil.copy2(package_dir/'xingrui-manager-system.apk', out/'xingrui-manager.apk')
        if not args.platform:
            for stale in ('xingrui-manager-system.apk','xingrui-manager-system.apk.idsig'):
                target = (out/stale).resolve()
                if target.parent != out.resolve(): raise RuntimeError('Unexpected stale output path')
                target.unlink(missing_ok=True)
        (out/f'{archive.name}.sha256').write_text(sha256(archive)+'  '+archive.name+'\n',encoding='utf-8')
    print(f'Release archive: {archive}')

if __name__ == '__main__': main()
