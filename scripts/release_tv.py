#!/usr/bin/env python3
"""Single-repository release tooling. Importing this module has no side effects."""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import time
import zipfile
import importlib.util
from pathlib import Path, PurePosixPath, PureWindowsPath

REPOSITORY = 'zhengdianqian/hongguoTV'
PACKAGE = 'com.hongguotv.nativeapp'
CERTIFICATE = '6f56b0ac11219f5a953d723874dc054cb864c56e74299d4f6e9e71370ce0db9c'
ROOT = Path(__file__).resolve().parents[1]
NOTES = (
NOTES = (
    '- 全新应用图标：红苹果徽章内的复古电视，背景透明（应用内深色界面上不再出现白色方块），应用内品牌图同步更新。\n'
    '- 同步上游 0.16.37：网页搜索返回 HTTP 403、444 或 HTML 时恢复搜索与翻页；备用搜索缺少漫剧或短剧标签时保留另一类结果'
    '（#220）；详情网页未返回剧集数据时保留已选剧集并直接读取分集目录（#216、#221、#222）。\n'
    '- 修复清晰度逻辑：设置选 1080P 后每一集（含自动连播/预取）都优先 1080P，片源缺失或本机无法解码时才逐级下降；'
    '锁定清晰度不再报播放信息错误。播放页移除多余的清晰度按钮，画质统一在设置里选择。\n'
    '- 更新地址只保留 GitHub 与 GitCode 两个来源：检查更新与下载安装包在 GitHub 不可用时自动回退 GitCode 镜像，国内网络可正常在线更新。\n'
    '- 新增 GitCode 国内镜像仓库（https://gitcode.com/gcw_SJfJuNGT/hongguoTV/releases），自动同步代码与全部安装包，供国内下载使用。'
)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def version_tuple(tag):
    match = re.fullmatch(r'kotlin-v(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)', tag)
    require(match is not None, 'Expected stable tag kotlin-vMAJOR.MINOR.PATCH')
    return tuple(map(int, match.groups()))


def source_version(text, tag):
    version_tuple(tag)
    # 个人维护构建通过环境变量注入版本，避免长期修改上游的 versionName/versionCode 行。
    env_version = os.environ.get('HONGGUOTV_VERSION_NAME')
    env_code = os.environ.get('HONGGUOTV_VERSION_CODE')
    if env_version or env_code:
        require(env_version and env_code, 'Missing fork version environment')
        require(tag == 'kotlin-v' + env_version, 'Tag does not match environment versionName')
        version_tuple('kotlin-v' + env_version)
        require(0 < int(env_code) <= 2147483647, 'Invalid versionCode')
        return env_version, int(env_code), 21
    version = re.search(r'versionName\s*=.*\?:\s*"([^"]+)"', text)
    code = re.search(r'versionCode\s*=.*\?:\s*(\d+)', text)
    sdk = re.search(r'minSdk\s*=\s*(\d+)', text)
    require(version and code and sdk, 'Missing source version or SDK')
    require(tag == 'kotlin-v' + version[1], 'Tag does not match source versionName')
    require(0 < int(code[1]) <= 2147483647, 'Invalid versionCode')
    require(int(sdk[1]) == 21, 'Release must retain API21 compatibility')
    return version[1], int(code[1]), int(sdk[1])


def safe_source_paths(paths):
    for name in paths:
        path = Path(name)
        # Windows 的 Path('/tmp/key').is_absolute() 为 False，需同时按 POSIX 与 Windows 语义判定。
        absolute = any(p.is_absolute() for p in (path, PurePosixPath(name), PureWindowsPath(name)))
        require(not absolute and '..' not in path.parts, 'Unsafe archive path')
        require(not any(part in ('build', '.gradle', '.kotlin', '.git', 'node_modules') for part in path.parts), 'Build/cache tracked in source')
        require(not name.endswith(('.jks', '.keystore', '.pem', '.p12', 'keystore.properties', 'local.properties')) and not any(part.startswith('.env') and part != '.env.example' for part in path.parts), 'Local credential material tracked in source')


def validate_apk(badging, signature, version, code, sdk):
    package = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", badging, re.M)
    require(package and package.groups() == (PACKAGE, str(code), version), 'APK package/version mismatch')
    minimum = re.search(r"^sdkVersion:'(\d+)'", badging, re.M)
    require(minimum and minimum[1] == str(sdk), 'APK minSdk mismatch')
    certs = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$', signature, re.M)
    require(certs == [CERTIFICATE], 'APK must use the original release certificate')
    require(re.search(r'^Verified using v1 scheme .*: true$', signature, re.M), 'API21 requires verified v1 signing')


def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def metadata(tag, version, code, sdk, commit, name, size, digest):
    require(tag == 'kotlin-v' + version, 'Metadata tag mismatch')
    version_tuple(tag)
    require(name == f'hongguotv-kotlin-{version}-android5.apk', 'Unsafe APK filename')
    require(re.fullmatch(r'[0-9a-f]{40}', commit), 'Invalid source commit')
    require(re.fullmatch(r'[0-9a-f]{64}', digest), 'Invalid APK digest')
    require(0 < size <= 80 * 1024 * 1024 and sdk == 21 and 0 < code <= 2147483647, 'Invalid APK size/SDK/versionCode')
    return dict(schema=1, packageName=PACKAGE, versionCode=code, versionName=version,
                minSdk=sdk, tag=tag, sourceCommit=commit,
                apk=dict(name=name, size=size, sha256=digest), notes=NOTES)


def verify_assets(assets, files):
    require(len(assets) == len(files), 'Unexpected or missing release assets')
    for path in files:
        matches = [asset for asset in assets if asset['name'] == path.name]
        require(len(matches) == 1, 'Missing/duplicate uploaded asset')
        asset = matches[0]
        require(asset['state'] == 'uploaded' and asset['size'] == path.stat().st_size
                and asset.get('digest') == 'sha256:' + sha256(path), 'Uploaded asset hash/size mismatch')


def run(*args):
    return subprocess.check_output(args, cwd=ROOT, text=True).strip()


def api(endpoint, *args):
    return json.loads(run('gh', 'api', f'repos/{REPOSITORY}/{endpoint}', *args))


def release_including_draft(tag, required=True):
    # 实测：/releases 列表和 /releases/tags/{tag} 都不返回草稿，
    # 只有 GraphQL release(tagName:) 与 /releases/{id} 能读到草稿。
    # 因此先按标签取 published，再退回 GraphQL 取 databaseId 后按 ID 读取。
    try:
        return api('releases/tags/' + tag)
    except subprocess.CalledProcessError:
        pass
    owner, name = REPOSITORY.split('/')
    query = ('query($owner: String!, $name: String!, $tag: String!) {'
             ' repository(owner: $owner, name: $name) { release(tagName: $tag) { databaseId } } }')
    # GitHub 偶发 502/503/504 网关错误，发布流程不能因此中断：短暂重试后仍失败，
    # 按“没有草稿”处理；若实际存在同名 Release，随后的创建调用会给出明确冲突错误。
    for attempt in range(5):
        try:
            result = json.loads(run('gh', 'api', 'graphql', '-f', 'query=' + query,
                                    '-f', 'owner=' + owner, '-f', 'name=' + name, '-f', 'tag=' + tag))
            break
        except subprocess.CalledProcessError as error:
            output = (getattr(error, 'output', '') or '') + str(error)
            transient = any(code in output for code in ('HTTP 5', 'timeout', 'timed out', 'connection reset'))
            if not transient or attempt == 4:
                if transient:
                    return None
                raise
            time.sleep(5 * (attempt + 1))
    found = ((result.get('data') or {}).get('repository') or {}).get('release')
    require(found is not None or not required, 'Release missing from repository')
    return api('releases/' + str(found['databaseId'])) if found else None


# Explicit filenames prevent an old single-APK build from being published by accident.
APK_VARIANTS = (
    ('', 'android5', {'armeabi-v7a', 'arm64-v8a', 'x86', 'x86_64'}),
    ('platform/', 'android6', set()),
    ('platform/', 'android6-arm32-v7a', set()),
    ('platform/', 'android6-arm64-v8a', set()),
)


def apk_filename(suffix, kind='release'):
    abi = {'android6': 'universal', 'android6-arm32-v7a': 'armeabi-v7a',
           'android6-arm64-v8a': 'arm64-v8a'}.get(suffix)
    return f'app-{abi}-{kind}.apk' if abi else f'app-{kind}.apk'


def apk_filters(suffix):
    abi = {'android6-arm32-v7a': 'armeabi-v7a', 'android6-arm64-v8a': 'arm64-v8a'}.get(suffix)
    return [dict(filterType='ABI', value=abi)] if abi else []


def validate_apk_abis(path, expected):
    with zipfile.ZipFile(path) as package:
        names = package.namelist()
        actual = {name.split('/')[1] for name in names if name.startswith('lib/') and name.endswith('.so')}
        require(actual == expected, f'{path.name}: APK ABI mismatch: {actual} != {expected}')
        require({f'lib/{abi}/libffmpegJNI.so' for abi in expected} <= set(names),
                f'{path.name}: missing Android 5 AAC native decoder')


def prepare_apks(version, code, sdk, out):
    buildtools = Path(os.environ['ANDROID_HOME']) / 'build-tools/36.0.0'
    sources = [(ROOT / 'kotlin-tv/app/build' / variant / 'outputs/apk/release' / apk_filename(suffix), suffix, abis)
               for variant, suffix, abis in APK_VARIANTS]
    require(all(path.is_file() for path, _, _ in sources), 'Release requires Android 5 and Android 6 universal, ARM32 and ARM64 APKs')
    for path, suffix, _ in sources:
        listing = path.parent / 'output-metadata.json'
        require(listing.is_file(), 'Missing APK build output metadata')
        elements = json.loads(listing.read_text()).get('elements', [])
        matches = [item for item in elements if item.get('outputFile') == path.name]
        require(len(matches) == 1 and matches[0].get('filters') == apk_filters(suffix)
                and matches[0].get('versionCode') == code and matches[0].get('versionName') == version,
                'Mismatched current build output')
    # Check every package before copying any release assets or creating a draft.
    for path, _, abis in sources:
        validate_apk(run(str(buildtools / 'aapt'), 'dump', 'badging', str(path)),
                     run(str(buildtools / 'apksigner'), 'verify', '--verbose', '--min-sdk-version',
                         str(21 if abis else 23), '--print-certs', str(path)), version, code, 21 if abis else 23)
        validate_apk_abis(path, abis)
    apks = []
    for path, suffix, _ in sources:
        target = out / f'hongguotv-kotlin-{version}-{suffix}.apk'
        shutil.copy2(path, target)
        apks.append(target)
    return apks


def prepare(tag):
    version, code, sdk = source_version(
        (ROOT / 'kotlin-tv/app/build.gradle.kts').read_text(encoding='utf-8'), tag)
    commit = run('git', 'rev-parse', 'HEAD')
    require(run('git', 'rev-parse', tag + '^{commit}') == commit, 'Checkout is not tagged commit')
    paths = run('git', 'ls-tree', '-r', '--name-only', 'HEAD').splitlines()
    safe_source_paths(paths)
    out = ROOT / 'outputs'
    out.mkdir(exist_ok=True)
    apks = prepare_apks(version, code, sdk, out)
    apk = apks[0]  # Existing updater clients continue to receive the universal APK.
    data = metadata(tag, version, code, sdk, commit, apk.name, apk.stat().st_size, sha256(apk))
    platform = apks[1]
    data['platformApk'] = dict(name=platform.name, size=platform.stat().st_size, sha256=sha256(platform))
    manifest = out / 'update.json'
    manifest.write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    source = out / f'hongguotv-{tag}-source.zip'
    run('git', 'archive', '--format=zip', f'--prefix=hongguotv-{tag}/', '--output', str(source), 'HEAD')
    # Ship the exact native dependency sources alongside wrapper/relink build scripts.
    spec = importlib.util.spec_from_file_location('native_audio', ROOT / 'kotlin-tv/decoder-ffmpeg/tools/build_native.py')
    native_audio = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(native_audio)
    archive = native_audio.source_archive()
    with zipfile.ZipFile(source, 'a', compression=zipfile.ZIP_STORED) as bundle:
        bundle.write(archive, f'hongguotv-{tag}/third-party/{archive.name}')
    checks = out / 'SHA256SUMS'
    checks.write_text(''.join(f'{sha256(p)}  {p.name}\n' for p in (*apks, source, manifest)), encoding='utf-8')
    # 显式 UTF-8：Windows/中文区域默认编码会把说明写成 GBK 字节，GitHub Releases 页面显示乱码。
    changes = commit_changes(previous_release_tag(tag))
    (out / 'release-notes.md').write_text(f'''hongguoTV {version}（versionCode {code}），Android 5.0+。\n\n本次变更：\n{changes}\n\n{NOTES}\n\n原发布证书签名，可同签名覆盖安装并保留本机记录。旧 0.9 更新器不识别 API21 元数据，首次需手动安装，请勿先卸载。\n\n源码提交：{commit}。附 Android 6+ ARM32（android6-arm32-v7a）、ARM64（android6-arm64-v8a）及通用包（android6），均无 FFmpeg；Android 5 兼容通用包（android5）保留 FFmpeg。无原生库时 ARM 分包的可执行代码可能相同，分包仍由 Gradle ABI 输出生成，不通过重命名通用包代替。新版客户端按系统版本更新，旧客户端先经兼容包升级。附对应完整源码 ZIP（含 GPL-3.0 和第三方许可）、update.json、SHA256SUMS。已通过自动化测试、Release 静态检查和正式签名构建；电视真机兼容性由设备测试继续验证。\n\n构建要求与步骤见源码 kotlin-tv/AUTO_UPDATES.md；版本取自该标签的 Gradle 配置，不使用运行次数改写版本。\n''', encoding='utf-8')
    return data, [*apks, source, manifest, checks]


def previous_release_tag(tag):
    """上一个已发布的本机版本标签；没有时返回 None。"""
    tags = [t for t in run('git', 'tag', '--list', 'kotlin-v*', '--sort=-v:refname').split() if t != tag]
    return tags[0] if tags else None


def commit_changes(previous):
    """把两个发布标签之间的提交整理成 Release 的「本次变更」，避免每版说明一模一样。"""
    args = ['log', '--no-merges', '--pretty=format:- %s']
    args.append(f'{previous}..HEAD' if previous else '-30')
    text = run('git', *args).strip()
    return text or '- 维护性更新，无用户可见变化'


def released_native_version(tag):
    # Earlier native preview builds were sometimes marked stable/latest.
    preview = re.fullmatch(r'preview-v(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)-\d{8}', tag)
    return tuple(map(int, preview.groups())) if preview else version_tuple(tag)


def validate_local_publish(tag):
    version_tuple(tag)
    require(not os.environ.get('GITHUB_ACTIONS'), 'Use workflow publishing inside Actions')
    require(run('git', 'remote', 'get-url', 'origin') in
            (f'https://github.com/{REPOSITORY}.git', f'https://github.com/{REPOSITORY}', f'git@github.com:{REPOSITORY}.git'),
            'Local release requires canonical origin')
    require(not run('git', 'status', '--porcelain'), 'Local release requires a clean checkout')
    head = run('git', 'rev-parse', 'HEAD')
    refs = run('git', 'ls-remote', 'origin', 'refs/heads/main', f'refs/tags/{tag}', f'refs/tags/{tag}^{{}}')
    remote = dict(line.split()[::-1] for line in refs.splitlines())
    require(remote.get('refs/heads/main') == head, 'Local release must match remote main')
    require(remote.get(f'refs/tags/{tag}^{{}}', remote.get(f'refs/tags/{tag}')) == head,
            'Local release tag must already point to remote main')


def publish(tag, local=False):
    if local:
        validate_local_publish(tag)
    else:
        require(os.environ.get('GITHUB_REPOSITORY') == REPOSITORY and os.environ.get('GITHUB_REF') == 'refs/tags/' + tag, 'Publishing only allowed from canonical repository tag workflow')
    data, files = prepare(tag)
    # List successfully before interpreting absence. Authentication/network errors fail closed.
    pages = json.loads(run('gh', 'api', '--paginate', '--slurp', f'repos/{REPOSITORY}/releases?per_page=100'))
    releases = [release for page in pages for release in page]
    existing = next((r for r in releases if r['tag_name'] == tag), None)
    if existing and not existing['draft']:
        print('Already published; leaving all assets and latest unchanged.')
        return
    # Strict stable tags only. Unknown stable formats require manual review, never guess latest.
    published = [r for r in releases if not r['draft'] and not r['prerelease']]
    for release in published:
        # Legacy React Native releases are a different package, not native updates.
        if not release['tag_name'].startswith('kotlin-v'):
            continue
        previous = version_tuple(release['tag_name'])
        require(previous < version_tuple(tag), 'Refusing older/equal version release; latest cannot go backwards')
        if any(a['name'] == 'update.json' for a in release['assets']):
            old = json.loads(run('gh', 'release', 'download', release['tag_name'], '--repo', REPOSITORY, '--pattern', 'update.json', '--output', '-'))
            require(data['versionCode'] > old['versionCode'], 'versionCode must increase beyond published updates')
        else:
            require(previous < (0, 10, 0), 'Published native release missing update.json; review manually')
    if published:
        latest = api('releases/latest')
        require(released_native_version(latest['tag_name']) < version_tuple(tag), 'Latest cannot go backwards')
    # 列表接口不含草稿；失败重跑时要按标签找回已存在的草稿，避免重复创建。
    existing = existing or release_including_draft(tag, required=False)
    notes = ROOT / 'outputs/release-notes.md'
    if existing:
        require(existing['target_commitish'] == data['sourceCommit'], 'Draft belongs to a different commit')
        require(set(a['name'] for a in existing['assets']) <= set(p.name for p in files), 'Draft has unexpected assets; review manually')
    else:
        run('gh', 'release', 'create', tag, '--repo', REPOSITORY, '--verify-tag', '--target', data['sourceCommit'], '--draft', '--title', f'红果 TV {data["versionName"]}', '--notes-file', str(notes))
    # Only drafts are replaceable. Workflow serialization prevents two publishers racing.
    run('gh', 'release', 'upload', tag, '--repo', REPOSITORY, *map(str, files), '--clobber')
    draft = release_including_draft(tag)
    require(draft['draft'], 'Release unexpectedly published before validation')
    verify_assets(draft['assets'], files)
    run('gh', 'release', 'edit', tag, '--repo', REPOSITORY, '--draft=false', '--latest=true', '--notes-file', str(notes))
    result = api('releases/tags/' + tag)
    require(not result['draft'], 'Release did not publish')
    verify_assets(result['assets'], files)
    require(api('releases/latest')['tag_name'] == tag, 'Latest verification failed')
    print(f'Published {tag}: {data["apk"]["sha256"]}')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('action', choices=['validate', 'prepare', 'publish'])
    parser.add_argument('tag')
    parser.add_argument('--local', action='store_true', help='Publish verified remote main/tag using local signing and gh authentication')
    args = parser.parse_args()
    if args.action == 'validate':
        print(source_version(
            (ROOT / 'kotlin-tv/app/build.gradle.kts').read_text(encoding='utf-8'), args.tag))
    elif args.action == 'prepare':
        prepare(args.tag)
    else:
        publish(args.tag, local=args.local)


if __name__ == '__main__':
    main()
