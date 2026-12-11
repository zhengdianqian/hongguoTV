#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""GitHub → GitCode 自动镜像工具：代码/标签与 Release 附件的零维护同步。

GitCode 仓库仅作为国内下载镜像，内容永远以 GitHub 为准，同步全部自动化：
- ensure-repo：GitCode 仓库不存在时自动创建公开仓库；
- push-mirror：镜像式推送，让 GitCode 端分支/标签与 GitHub 完全一致；
- mirror-release：把指定 GitHub Release 的标题、说明与附件同步到 GitCode（按附件名幂等）。

凭据：环境变量 GITCODE_OWNER（GitCode 用户名）与 GITCODE_TOKEN（GitCode 访问令牌）。
GitHub 侧使用公开匿名接口，设置 GITHUB_TOKEN 可避免限流。
"""
import argparse
import json
import os
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GITHUB_REPOSITORY = 'zhengdianqian/hongguoTV'
REPO_NAME = 'hongguoTV'
API = 'https://api.gitcode.com/api/v5'


def fail(message):
    print(f'错误：{message}', file=sys.stderr)
    raise SystemExit(1)


def credentials():
    owner = os.environ.get('GITCODE_OWNER') or fail('缺少环境变量 GITCODE_OWNER（GitCode 用户名）')
    token = os.environ.get('GITCODE_TOKEN') or fail('缺少环境变量 GITCODE_TOKEN（GitCode 访问令牌）')
    return owner, token


def gitcode(method, path, token, *, body=None, params=None):
    """调用 GitCode v5 API，返回 (状态码, JSON)；错误体原样带回便于排查。"""
    url = f'{API}{path}'
    if params:
        url += '?' + urllib.parse.urlencode({key: value for key, value in params.items() if value is not None})
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(url, data=data, method=method, headers={
        'Accept': 'application/json',
        'Authorization': f'Bearer {token}',
        'Content-Type': 'application/json',
    })
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            payload = response.read()
            return response.status, json.loads(payload) if payload else {}
    except urllib.error.HTTPError as error:
        payload = error.read()
        try:
            return error.code, json.loads(payload)
        except ValueError:
            return error.code, {'raw': payload.decode('utf-8', 'replace')}


def ensure_repo():
    owner, token = credentials()
    status, payload = gitcode('GET', f'/repos/{owner}/{REPO_NAME}', token)
    if status == 200:
        print(f'GitCode 仓库已存在：{payload.get("html_url", "")}')
        return
    if status != 404:
        fail(f'查询 GitCode 仓库失败（HTTP {status}）：{payload}')
    status, payload = gitcode('POST', '/user/repos', token, body={
        'name': REPO_NAME,
        'description': '红果 TV 国内下载镜像，自动同步自 GitHub（zhengdianqian/hongguoTV），请勿在此手动提交。',
        'private': False,
        'auto_init': False,
    })
    if status not in (200, 201):
        fail(f'自动创建 GitCode 仓库失败（HTTP {status}）：{payload}\n'
             f'请在 gitcode.com 手动创建公开空仓库 {owner}/{REPO_NAME} 后重试。')
    print(f'已创建 GitCode 仓库：{payload.get("html_url", "")}')


def push_mirror():
    owner, token = credentials()
    remote = f'https://oauth2:{token}@gitcode.com/{owner}/{REPO_NAME}.git'
    # CI 在 tag 触发时是游离 HEAD 检出（没有本地分支），git push --mirror 会试图删除
    # GitCode 端分支而被默认分支保护拒绝。先把 GitHub 分支/标签取到专用命名空间，
    # 再镜像式推送：--force 跟随 GitHub 历史，--prune 删除 GitCode 端已不存在的分支与标签。
    namespace = 'refs/hongguotv-mirror'
    for kind in ('heads', 'tags'):
        result = subprocess.run(['git', 'fetch', 'origin', f'+refs/{kind}/*:{namespace}/{kind}/*'], cwd=ROOT)
        if result.returncode != 0:
            fail(f'git fetch {kind} 失败')
    result = subprocess.run(['git', 'push', '--force', '--prune', remote,
                             f'+{namespace}/heads/*:refs/heads/*',
                             f'+{namespace}/tags/*:refs/tags/*'], cwd=ROOT)
    if result.returncode != 0:
        fail('git push 镜像失败')
    print('代码与标签已镜像到 GitCode')


def github_release(tag):
    headers = {'Accept': 'application/vnd.github+json', 'User-Agent': 'hongguotv-mirror'}
    token = os.environ.get('GITHUB_TOKEN')
    if token:
        headers['Authorization'] = f'Bearer {token}'
    url = f'https://api.github.com/repos/{GITHUB_REPOSITORY}/releases/tags/{urllib.parse.quote(tag)}'
    request = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.loads(response.read())


def download(url, destination):
    request = urllib.request.Request(url, headers={'User-Agent': 'hongguotv-mirror'})
    with urllib.request.urlopen(request, timeout=600) as response, open(destination, 'wb') as output:
        while True:
            chunk = response.read(1024 * 1024)
            if not chunk:
                break
            output.write(chunk)


def mirror_release(tag):
    owner, token = credentials()
    release = github_release(tag)
    quoted = urllib.parse.quote(tag, safe='')
    status, existing = gitcode('GET', f'/repos/{owner}/{REPO_NAME}/releases/tags/{quoted}', token)
    if status == 404:
        status, existing = gitcode('POST', f'/repos/{owner}/{REPO_NAME}/releases', token, body={
            'tag_name': tag,
            'target_commitish': release.get('target_commitish'),
            'name': release.get('name') or tag,
            'body': release.get('body') or '',
            'release_status': 'pre' if release.get('prerelease') else 'latest',
        })
        if status not in (200, 201):
            fail(f'创建 GitCode Release 失败（HTTP {status}）：{existing}')
        print(f'已创建 GitCode Release：{tag}')
    elif status != 200:
        fail(f'查询 GitCode Release 失败（HTTP {status}）：{existing}')
    uploaded = {asset.get('name') for asset in existing.get('assets') or []}
    expected = []
    for asset in release.get('assets') or []:
        name = asset['name']
        expected.append(name)
        if name in uploaded:
            print(f'附件已存在，跳过：{name}')
            continue
        with tempfile.TemporaryDirectory() as directory:
            local = Path(directory) / name
            print(f'下载 GitHub 附件：{name}')
            download(asset['browser_download_url'], local)
            status, target = gitcode('GET', f'/repos/{owner}/{REPO_NAME}/releases/{quoted}/upload_url',
                                     token, params={'file_name': name})
            if status != 200 or not target.get('url'):
                fail(f'获取附件上传地址失败（HTTP {status}）：{target}')
            request = urllib.request.Request(target['url'], data=local.read_bytes(), method='PUT',
                                             headers=target.get('headers') or {})
            with urllib.request.urlopen(request, timeout=600) as response:
                if response.status not in (200, 201, 204):
                    fail(f'上传附件失败（HTTP {response.status}）：{name}')
            print(f'已上传附件：{name}')
    status, final = gitcode('GET', f'/repos/{owner}/{REPO_NAME}/releases/tags/{quoted}', token)
    if status != 200:
        fail(f'复核 GitCode Release 失败（HTTP {status}）：{final}')
    names = {asset.get('name') for asset in final.get('assets') or []}
    missing = [name for name in expected if name not in names]
    if missing:
        fail(f'GitCode 附件缺失：{missing}')
    print(f'Release {tag} 同步完成，共 {len(expected)} 个附件：')
    for name in expected:
        print(f'  https://gitcode.com/{owner}/{REPO_NAME}/releases/download/{tag}/{name}')


def main():
    parser = argparse.ArgumentParser(description='GitHub → GitCode 自动镜像工具')
    sub = parser.add_subparsers(dest='command', required=True)
    sub.add_parser('ensure-repo', help='GitCode 仓库不存在时自动创建公开仓库')
    sub.add_parser('push-mirror', help='镜像式推送同步代码与标签')
    release = sub.add_parser('mirror-release', help='同步指定 GitHub Release 的标题、说明与附件')
    release.add_argument('--tag', required=True, help='GitHub Release 标签，例如 kotlin-v1.2.0')
    args = parser.parse_args()
    if args.command == 'ensure-repo':
        ensure_repo()
    elif args.command == 'push-mirror':
        push_mirror()
    else:
        mirror_release(args.tag)


if __name__ == '__main__':
    main()
