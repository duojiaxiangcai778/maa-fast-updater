"""Official GitHub downloads for the Linux updater, with bounded recovery."""
from __future__ import annotations

import errno
import http.client
import json
import re
import socket
import ssl
import time
import urllib.error
import urllib.parse
import urllib.request


class NetworkFailure(RuntimeError):
    """A message suitable for display without including signed URLs."""


def official_url(url):
    parsed = urllib.parse.urlsplit(url)
    host = parsed.hostname or ""
    return (parsed.scheme == "https" and not parsed.username and not parsed.password
            and parsed.port in (443, None) and
            (host in {"github.com", "api.github.com", "codeload.github.com"}
             or host.endswith(".githubusercontent.com")))


class SafeRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not official_url(newurl):
            raise ValueError("下载重定向到了非官方地址，已终止")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def request(link, *, timeout, extra=None):
    if not official_url(link):
        raise ValueError("只允许 GitHub 官方 HTTPS 地址")
    headers = {"User-Agent": "MAA-Fast-Updater-Linux", "Accept": "*/*",
               "Accept-Encoding": "identity"}
    headers.update(extra or {})
    req = urllib.request.Request(link, headers=headers)
    response = urllib.request.build_opener(SafeRedirect()).open(req, timeout=timeout)
    if not official_url(response.geturl()):
        response.close()
        raise ValueError("无法核实下载来源")
    return response


TRANSIENT = (urllib.error.URLError, TimeoutError, ConnectionError,
             socket.gaierror, ssl.SSLError, http.client.HTTPException)


def describe(error):
    cause = getattr(error, "reason", error)
    if isinstance(cause, ssl.SSLCertVerificationError):
        raise ValueError("服务器证书验证失败。请检查系统时间或网络，未关闭证书验证。") from error
    if isinstance(error, urllib.error.HTTPError):
        code = error.code
        error.close()
        if code in (403, 429):
            return "GitHub 暂时限制了访问"
        if code == 404:
            return "没有找到对应的官方发布"
        if code in (401, 407, 451):
            raise NetworkFailure(f"网络或代理拒绝访问（HTTP {code}）") from error
        return f"服务器暂时不可用（HTTP {code}）"
    if isinstance(cause, socket.gaierror):
        return "无法解析 GitHub 地址"
    if isinstance(cause, TimeoutError) or "timed out" in str(cause).lower():
        return "连接 GitHub 超时"
    if isinstance(cause, ssl.SSLError):
        return "加密连接中断"
    if isinstance(cause, OSError) and cause.errno in (errno.ENETUNREACH, errno.EHOSTUNREACH):
        return "网络不可达"
    return "下载连接中断"


def metadata(link, timeout):
    with request(link, timeout=timeout, extra={"Accept": "application/vnd.github+json"}) as r:
        raw = r.read(4 * 1024**2 + 1)
        if len(raw) > 4 * 1024**2:
            raise ValueError("发布信息过大")
        try:
            data = json.loads(raw)
        except (ValueError, UnicodeError) as exc:
            raise NetworkFailure("官方版本信息不完整，请稍后重试") from exc
        if not isinstance(data, dict) or not isinstance(data.get("assets"), list):
            raise ValueError("无法识别官方发布信息")
        if data.get("draft") or data.get("prerelease"):
            raise ValueError("没有找到正式版发布")
        return data


def release(repo, make_filename, bundled, progress):
    api = f"https://api.github.com/repos/{repo}/releases/"
    public = f"https://github.com/{repo}/releases/"
    reason = ""
    api_blocked = False
    for attempt in range(3):
        try:
            if attempt == 1 or api_blocked:
                # Resolve GitHub's own latest tag, not a third-party version feed.
                with request(public + "latest", timeout=10) as r:
                    target = urllib.parse.urlsplit(r.geturl())
                if target.hostname != "github.com" or not target.path.startswith(f"/{repo}/releases/tag/"):
                    raise NetworkFailure("官方发布页没有返回有效版本")
                tag = target.path.rsplit("/", 1)[-1]
                name = make_filename(tag)
                for v in bundled:
                    if v["name"] == name and v["tag"] == tag:
                        return dict(v, url=public+"download/"+tag+"/"+name)
                if api_blocked:
                    raise NetworkFailure("GitHub 暂时限流，无法校验新版，请稍后重试")
                data = metadata(api + "tags/" + tag, 10)
                if data.get("tag_name") != tag:
                    raise ValueError("发布标签与官方页面不一致")
            else:
                data = metadata(api+"latest", 8 if not attempt else 14)
            tag = data.get("tag_name")
            if not isinstance(tag, str):
                raise ValueError("官方没有提供有效的版本号")
            name = make_filename(tag)
            for asset in data["assets"]:
                if asset.get("name") != name:
                    continue
                digest = asset.get("digest") or ""
                if not re.fullmatch("sha256:[a-f0-9]{64}", digest):
                    raise ValueError("官方未提供文件校验值，暂不安装")
                link = public+"download/"+tag+"/"+name
                if asset.get("browser_download_url") != link:
                    raise ValueError("官方发布地址异常")
                size = asset.get("size")
                if not isinstance(size, int) or not 0 < size <= 3 * 1024**3:
                    raise ValueError("官方安装包大小异常")
                item = dict(name=name, tag=tag, size=size, sha=digest[7:], url=link)
                asset_id = asset.get("id")
                if type(asset_id) is int and asset_id > 0:
                    item["alternate"] = api+"assets/"+str(asset_id)
                return item
            raise ValueError("这次发布没有适合本机架构的安装包")
        except TRANSIENT + (NetworkFailure,) as exc:
            reason = str(exc) if isinstance(exc, NetworkFailure) else describe(exc)
            if isinstance(exc, urllib.error.HTTPError):
                limited = exc.code in (403, 429) or bool((exc.headers or {}).get("Retry-After"))
                if limited and not attempt:
                    api_blocked = True
                elif limited or api_blocked:
                    break
            if attempt == 2 or (api_blocked and attempt):
                break
            progress(f"{reason}，正在通过其他官方入口重试（{attempt+2}/3）")
            time.sleep(0.4 * (attempt+1))
    raise NetworkFailure(reason + "。未能确认最新版本，稍后可再试。")


def download(link, dest, progress, limit, *, expected=None, alternate=None):
    """Resume within this operation. Never join two unverified moving snapshots."""
    done = 0
    last = 0
    message = ""
    primary_blocked = False
    if expected is not None and not 0 < expected <= limit:
        raise ValueError("安装包大小无效")
    with dest.open("xb") as output:
        for attempt in range(4):
            use_alt = bool(alternate and (attempt % 2 or primary_blocked))
            url = alternate if use_alt else link
            headers = {"Accept": "application/octet-stream"} if use_alt else {}
            if done and expected:
                headers["Range"] = f"bytes={done}-"
            try:
                with request(url, timeout=(12, 15, 20, 25)[attempt], extra=headers) as r:
                    if r.headers.get("Content-Encoding", "identity").lower() != "identity":
                        raise ValueError("服务器返回了不支持的压缩类型")
                    length = int(r.headers.get("Content-Length") or 0)
                    if r.status == 206:
                        match = re.fullmatch(r"bytes (\d+)-(\d+)/(\d+)", r.headers.get("Content-Range", ""))
                        if not match or expected is None:
                            raise ValueError("服务器返回了无效的分段响应")
                        start, end, total = map(int, match.groups())
                        if start != done or total != expected or end < start or end >= total or (
                                length and end+1-start != length):
                            raise ValueError("下载续传位置不一致，已停止以保护原安装")
                    elif r.status == 200:
                        if done:
                            output.seek(0)
                            output.truncate()
                            done = 0
                        if expected and length and length != expected:
                            raise http.client.IncompleteRead(b"")
                    else:
                        raise NetworkFailure("服务器没有返回文件")
                    if length < 0 or length + done > limit:
                        raise ValueError("下载包超过大小限制")
                    goal = expected or length
                    while True:
                        chunk = r.read1(256 * 1024)
                        if not chunk:
                            break
                        if done + len(chunk) > limit or (goal and done + len(chunk) > goal):
                            raise ValueError("下载内容超过预期大小")
                        output.write(chunk)
                        done += len(chunk)
                        if time.monotonic() - last > 0.45:
                            progress(f"已下载 {done/1048576:.1f} MiB" +
                                     (f" / {goal/1048576:.1f} MiB" if goal else ""))
                            last = time.monotonic()
                    if done and (not goal or done == goal):
                        return
                    raise http.client.IncompleteRead(b"")
            except TRANSIENT as exc:
                message = describe(exc)
                if isinstance(exc, urllib.error.HTTPError):
                    if exc.code == 416:
                        output.seek(0)
                        output.truncate()
                        done = 0
                    if exc.code in (403, 429) or (exc.headers or {}).get("Retry-After"):
                        if use_alt or not alternate:
                            break
                        primary_blocked = True
                if done and expected and done == expected:
                    return  # Caller must still verify the full SHA-256.
                if attempt == 3:
                    break
                verb = "续传" if done and expected else "重试"
                progress(f"{message}，准备{verb}（{attempt+2}/4）")
                time.sleep(0.5 * 2**attempt)
    raise NetworkFailure(message + "。下载未完成，原来的软件没有更改。")


# Only public, immutable release assets with an official digest can use these
# routes. Never forward an API request, signed URL, resource snapshot or token.
_MIRRORS = ("gh-proxy.org", "gh-proxy.com")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise NetworkFailure("加速线路发生重定向")


def _segment(link, total, start, stop, host):
    headers = {"Range": f"bytes={start}-{stop}", "Accept-Encoding": "identity",
               "User-Agent": "MAA-Fast-Updater-Linux"}
    req = urllib.request.Request("https://"+host+"/"+link, headers=headers)
    with urllib.request.build_opener(NoRedirect()).open(req, timeout=9) as r:
        if (r.status != 206 or r.headers.get("Content-Range") != f"bytes {start}-{stop}/{total}"
                or r.headers.get("Content-Encoding", "identity") != "identity"):
            raise NetworkFailure("分段信息不匹配")
        parts = bytearray()
        deadline = time.monotonic()+32
        while len(parts) <= stop-start:
            block = r.read1(min(128*1024, stop-start+1-len(parts)))
            if not block or time.monotonic() > deadline:
                raise TimeoutError()
            parts.extend(block)
        return parts


def _parallel(info, dest, progress):
    from concurrent.futures import ThreadPoolExecutor
    import hashlib
    link, total = info["url"], info["size"]
    group = 2*1024**2
    digest = hashlib.sha256()
    with dest.open("xb") as out, ThreadPoolExecutor(max_workers=6) as pool:
        for pos in range(0, total, group*6):
            def fetch(start):
                for i in range(len(_MIRRORS)):
                    try:
                        return _segment(link, total, start, min(start+group, total)-1,
                                        _MIRRORS[(start//group+i) % len(_MIRRORS)])
                    except TRANSIENT + (NetworkFailure,):
                        continue
                raise NetworkFailure("加速线路不可用")
            for data in pool.map(fetch, range(pos, min(pos+group*6, total), group)):
                digest.update(data)
                out.write(data)
                progress(f"分段下载 {out.tell()/1048576:.1f} MiB / {total/1048576:.1f} MiB")
    if digest.hexdigest() != info["sha"]:
        raise NetworkFailure("加速下载校验失败")


def package(info, dest, progress):
    """Use the same public package accelerators as Android, never for metadata."""
    if (info["size"] >= 16*1024**2 and re.fullmatch(r"[a-f0-9]{64}", info["sha"])
            and re.fullmatch(r"https://github\.com/[\w.-]+/[\w.-]+/releases/download/[\w.+-]+/[\w.+-]+", info["url"])
            and not dest.exists()):
        progress("正在分段下载公开安装包，安装前将核对官方 SHA-256")
        try:
            _parallel(info, dest, progress)
            return
        except NetworkFailure:
            dest.unlink(missing_ok=True)
            progress("加速线路失败，改从 GitHub 官方下载")
    download(info["url"], dest, progress, info["size"], expected=info["size"],
             alternate=info.get("alternate"))
