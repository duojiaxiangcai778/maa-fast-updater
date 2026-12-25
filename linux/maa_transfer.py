"""Official GitHub downloads for the Linux updater, with bounded recovery."""
from __future__ import annotations

import errno
import functools
import hashlib
import http.client
import json
import queue
import re
import socket
import ssl
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, field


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


_AUTO = object()
MIB = 1024**2


def _setting(schema, key):
    # Denial may report "direct" through GIO even with a manual GNOME proxy.
    return subprocess.check_output(
        ["gsettings", "get", "org.gnome.system.proxy" + schema, key],
        text=True, stderr=subprocess.DEVNULL, timeout=0.8
    ).strip().strip("'\"")


@functools.lru_cache(maxsize=2)
def _desktop_proxy(window):
    """Refresh desktop settings between operations, never read stored credentials."""
    if not sys.platform.startswith("linux"):
        return None
    try:
        if _setting("", "mode") != "manual":
            return None
        for section in (".https", ".http"):
            host = _setting(section, "host").strip()
            if not host or not re.fullmatch(r"[a-zA-Z0-9.:-]+", host):
                continue
            port = int(_setting(section, "port"))
            if 0 < port < 65536:
                if ":" in host:
                    host = "[" + host + "]"
                return f"http://{host}:{port}"
    except (OSError, ValueError, subprocess.SubprocessError):
        pass
    return None


def system_proxy(url):
    env = urllib.request.getproxies_environment()
    if urllib.request.proxy_bypass_environment(urllib.parse.urlsplit(url).hostname, env):
        return None
    proxy = env.get("https") or env.get("http") or env.get("all")
    if proxy:
        if "://" not in proxy:
            proxy = "http://" + proxy
        try:
            parsed = urllib.parse.urlsplit(proxy)
            if parsed.scheme in ("http", "https") and parsed.hostname and parsed.port != 0:
                return proxy
        except ValueError:
            pass
    return _desktop_proxy(int(time.monotonic() / 5))


def request(link, *, timeout, extra=None, proxy=_AUTO):
    if not official_url(link):
        raise ValueError("只允许 GitHub 官方 HTTPS 地址")
    headers = {"User-Agent": "MAA-Fast-Updater-Linux", "Accept": "*/*",
               "Accept-Encoding": "identity"}
    headers.update(extra or {})
    selected = system_proxy(link) if proxy is _AUTO else proxy
    def open_via(address):
        handler = urllib.request.ProxyHandler({"https": address} if address else {})
        opener = urllib.request.build_opener(handler, SafeRedirect())
        return opener.open(urllib.request.Request(link, headers=headers), timeout=timeout)
    try:
        response = open_via(selected)
    except TRANSIENT as exc:
        if (proxy is not _AUTO or not selected or isinstance(exc, urllib.error.HTTPError)
                or isinstance(getattr(exc, "reason", exc), ssl.SSLCertVerificationError)):
            raise
        response = open_via(None)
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


def _public_asset(public, tag, name):
    """On API rate limiting, pair GitHub's own asset digest with its exact byte count."""
    url = public + "download/" + tag + "/" + name
    with request(public + "expanded_assets/" + tag, timeout=8) as r:
        raw = r.read(2 * MIB + 1)
    if len(raw) > 2 * MIB:
        raise NetworkFailure("官方发布文件列表过大")
    path = urllib.parse.urlsplit(url).path
    matches = [item for item in re.findall(r"<li\b[^>]*>(.*?)</li>", raw.decode("utf8", "replace"), re.S)
               if 'href="' + path + '"' in item]
    digests = set(re.findall(r"sha256:([a-f0-9]{64})\b", matches[0])) if len(matches) == 1 else set()
    if len(digests) != 1:
        raise NetworkFailure("GitHub 暂时限流，未能核实新版的官方摘要")
    with request(url, timeout=8, extra={"Range": "bytes=0-0"}) as r:
        match = re.fullmatch(r"bytes 0-0/(\d+)", r.headers.get("Content-Range", ""))
        if r.status == 206 and match:
            size = int(match[1])
        elif r.status == 200 and r.headers.get("Content-Length", "").isdigit():
            size = int(r.headers["Content-Length"])
        else:
            raise NetworkFailure("无法确认官方文件大小")
    if not 0 < size <= 3 * 1024**3:
        raise ValueError("官方安装包大小异常")
    return dict(name=name, tag=tag, size=size, sha=digests.pop(), url=url)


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
                    return _public_asset(public, tag, name)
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


def download(link, dest, progress, limit, *, expected=None, alternate=None, routes=None):
    """Resume within this operation. Never join two unverified moving snapshots."""
    done = 0
    last = 0
    message = ""
    primary_blocked = False
    if expected is not None and not 0 < expected <= limit:
        raise ValueError("安装包大小无效")
    # Mutable resource snapshots stay on official HTTPS and never mix byte ranges.
    if routes is None and expected is None:
        proxy = system_proxy(link)
        if proxy:
            progress("正在测速 · 系统代理和官方直连")
            choices = _official_routes(link, proxy)
            routes = _rank(choices, None, progress)
            routes.extend(r for r in choices if r not in routes)
    routes = routes or []
    with dest.open("xb") as output:
        for attempt in range(4):
            use_alt = bool(alternate and (attempt % 2 or primary_blocked))
            url = alternate if use_alt else link
            headers = {"Accept": "application/octet-stream"} if use_alt else {}
            if done and expected:
                headers["Range"] = f"bytes={done}-"
            try:
                started = time.monotonic()
                baseline = done
                route = routes[attempt % len(routes)] if routes else None
                kwargs = {"proxy": route.proxy} if route else {}
                with request(url, timeout=(8, 10, 12, 15)[attempt], extra=headers, **kwargs) as r:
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
                            baseline = 0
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
                            elapsed = max(0.01, time.monotonic() - started)
                            speed = (done - baseline) / elapsed
                            progress(_progress(route.label if route else "GitHub", done, goal, speed))
                            last = time.monotonic()
                            if routes and attempt < len(routes)-1 and elapsed > 5 and speed < 160*1024:
                                raise TimeoutError()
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


# Only immutable public assets with an official SHA-256 may use these accelerators.
# Never forward API requests, proxy settings, signed URLs or resource snapshots.
_MIRRORS = ("gh-proxy.org", "gh-proxy.com", "ghfast.top", "gh.monlor.com",
            "github.ednovas.xyz", "fastgit.cc", "gh.chjina.com", "ghproxy.monkeyray.net",
            "ghfile.geekertao.top", "gh.nxnow.top", "wget.la")
_SAMPLE = 512 * 1024
_PROBE_WINDOW = 4.5
_BLOCK = 4 * MIB
_WORKERS = 6


@dataclass
class Route:
    label: str
    url: str = field(repr=False)
    proxy: str | None = field(default=None, repr=False)
    mirror: bool = False
    ranged: bool = False
    speed: float = 0


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if fp is not None:
            fp.close()
        raise NetworkFailure("加速线路发生重定向")


def _official_routes(url, proxy):
    return ([Route("系统代理", url, proxy)] if proxy else []) + [Route("官方直连", url)]


def _open(route, start, stop, timeout):
    headers = {"Accept-Encoding": "identity", "User-Agent": "MAA-Fast-Updater-Linux"}
    if start is not None:
        headers["Range"] = f"bytes={start}-{stop}"
    if not route.mirror:
        return request(route.url, timeout=timeout, extra=headers, proxy=route.proxy)
    parsed = urllib.parse.urlsplit(route.url)
    if (parsed.scheme != "https" or parsed.netloc not in _MIRRORS
            or parsed.query or parsed.fragment):
        raise ValueError("加速站地址无效")
    req = urllib.request.Request(route.url, headers=headers)
    return urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect()).open(
        req, timeout=timeout)


def _validate(r, total, start, stop, allow_full=False):
    if r.headers.get("Content-Encoding", "identity").lower() != "identity":
        raise NetworkFailure("响应编码不符")
    raw = r.headers.get("Content-Length")
    length = int(raw) if raw is not None else None
    if r.status == 200 and allow_full:
        if length is not None and (length <= 0 or (total is not None and length != total)):
            raise NetworkFailure("完整文件长度不符")
        return False
    span = re.fullmatch(r"bytes (\d+)-(\d+)/(\d+)", r.headers.get("Content-Range", ""))
    if r.status != 206 or not span:
        raise NetworkFailure("不支持分段下载")
    lo, hi, size = map(int, span.groups())
    if (lo != start or hi != min(stop, size - 1) or hi < lo or (total and size != total)
            or (length is not None and length != hi - lo + 1)):
        raise NetworkFailure("分段位置或长度不符")
    return True


def _sample(route, total, deadline):
    start = time.monotonic()
    limit = min(total or _SAMPLE, _SAMPLE)
    gzip = route.url.endswith(".tar.gz")
    with _open(route, 0, limit - 1, min(3.5, max(.1, deadline-start))) as r:
        route.ranged = _validate(r, total, 0, limit - 1, True)
        # Official redirects can be expensive. Reuse the verified CDN URL only in
        # this operation and via this route. It must never be printed or mirrored.
        if not route.mirror and official_url(r.geturl()):
            route.url = r.geturl()
        first = time.monotonic()
        count = 0
        prefix = b""
        while count < limit and time.monotonic() < deadline:
            part = r.read1(min(65536, limit - count))
            if not part:
                break
            if len(prefix) < 4:
                prefix += part[:4-len(prefix)]
            count += len(part)
            if count >= 65536 and time.monotonic() - first > 1.8:
                break
        if (count < min(32768, limit)
                or not prefix.startswith(b"\x1f\x8b" if gzip else b"PK\x03\x04")):
            raise NetworkFailure("样本不是预期的安装包")
        # Extrapolate to the real block size. A slow GitHub redirect must not
        # hide a fast CDN, nor should a quick response header count as throughput.
        body = time.monotonic() - first
        setup = (first - start) * count / _BLOCK
        route.speed = count / max(.01, body + setup)
        return route


def _rank(routes, total, progress):
    # A slow DNS lookup must not hold the fast routes hostage. Late workers
    # only own their short-lived response; they never touch the output file.
    deadline = time.monotonic() + _PROBE_WINDOW
    results = queue.Queue()
    def probe(route):
        try:
            results.put(_sample(route, total, deadline))
        except urllib.error.HTTPError as exc:
            exc.close()
            results.put(None)
        except (OSError, http.client.HTTPException, ValueError, NetworkFailure):
            results.put(None)
    for route in routes:
        threading.Thread(target=probe, args=(route,), daemon=True).start()
    ranked = []
    for _ in routes:
        try:
            found = results.get(timeout=max(0, deadline-time.monotonic()))
        except queue.Empty:
            break
        if found:
            ranked.append(found)
    ranked.sort(key=lambda item: (-item.speed, item.label != "系统代理", item.mirror))
    if ranked:
        progress("测速完成 · " + " / ".join(
            f"{r.label} {r.speed/MIB:.2f} MiB/s" for r in ranked[:3]))
    return ranked


class Progress(str):
    """CLI-compatible message with optional numeric progress for GTK."""
    fraction = None


def _progress(label, done, total, speed):
    fraction = f" / {total/MIB:.1f} MiB" if total else ""
    text = Progress(f"{label} · {done/MIB:.1f} MiB{fraction} · {speed/MIB:.2f} MiB/s")
    if total:
        text.fraction = min(1.0, done/total)
    return text


def _segment(route, total, start, stop, cancel, can_switch):
    with _open(route, start, stop, 5) as r:
        _validate(r, total, start, stop)
        parts = bytearray()
        begin = time.monotonic()
        wanted = stop-start+1
        while len(parts) < wanted:
            if cancel.is_set():
                raise NetworkFailure("分段已取消")
            block = r.read1(min(128*1024, wanted-len(parts)))
            elapsed = time.monotonic()-begin
            if not block or elapsed > 35:
                raise TimeoutError()
            parts.extend(block)
            if can_switch and elapsed > 3 and len(parts) / elapsed < 160 * 1024:
                raise TimeoutError()
        return parts


def _parallel(info, dest, progress, routes):
    """Use the fastest measured route. Discard only a failed block and rerank."""
    total = info["size"]
    cancel = threading.Event()
    lock = threading.Lock()
    retry_after = {r.label: 0.0 for r in routes}
    rates = {r.label: r.speed for r in routes}
    def fetch(start):
        stop = min(start + _BLOCK, total) - 1
        with lock:
            now = time.monotonic()
            order = sorted(routes, key=lambda r: (retry_after[r.label] > now, -rates[r.label]))
        # An isolated interruption can recover even with just one working route.
        for i, route in enumerate(order + order[:1]):
            if cancel.is_set():
                break
            try:
                before = time.monotonic()
                data = _segment(route, total, start, stop, cancel, i < len(order)-1)
                if len(data) != stop-start+1:
                    raise NetworkFailure("分段不完整")
                if len(data) == _BLOCK:
                    actual = len(data) / max(.01, time.monotonic()-before)
                    with lock:
                        rates[route.label] = .45 * rates[route.label] + .55 * actual
                        retry_after[route.label] = 0
                return start, data, route.label
            except (OSError, http.client.HTTPException, NetworkFailure, ValueError) as exc:
                if isinstance(exc, urllib.error.HTTPError):
                    exc.close()
                with lock:
                    retry_after[route.label] = time.monotonic() + 5
        raise NetworkFailure("无法取得完整分段")

    progress(f"分段下载 · {routes[0].label} · {_WORKERS} 路并发")
    with dest.open("xb") as out, ThreadPoolExecutor(max_workers=_WORKERS) as pool:
        starts = iter(range(0, total, _BLOCK))
        pending = set()
        def fill():
            while len(pending) < _WORKERS:
                start = next(starts, None)
                if start is None:
                    break
                pending.add(pool.submit(fetch, start))
        fill()
        done = 0
        begin = last = time.monotonic()
        try:
            while pending:
                future = next(as_completed(pending))
                pending.remove(future)
                pos, data, name = future.result()
                fill()
                out.seek(pos)
                out.write(data)
                done += len(data)
                now = time.monotonic()
                if now-last >= .35 or done == total:
                    progress(_progress(name, done, total, done / max(.01, now-begin)))
                    last = now
        finally:
            cancel.set()
            for job in pending:
                job.cancel()
    if done != total:
        raise NetworkFailure("分段下载不完整")


def _stream(route, total, dest, progress):
    with _open(route, None, None, 8) as r, dest.open("xb") as out:
        if r.status != 200:
            raise NetworkFailure("线路未返回完整文件")
        _validate(r, total, 0, total-1, True)
        started = last = time.monotonic()
        while out.tell() < total:
            block = r.read1(min(256*1024, total-out.tell()))
            if not block:
                raise NetworkFailure("文件提前结束")
            out.write(block)
            now = time.monotonic()
            if now-last >= .45 or out.tell() == total:
                speed = out.tell() / max(.01, now-started)
                progress(_progress(route.label, out.tell(), total, speed))
                last = now
                if now-started > 5 and speed < 160*1024:
                    raise TimeoutError()


def _valid_digest(path, expected):
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(MIB), b""):
            digest.update(block)
    return digest.hexdigest() == expected


def package(info, dest, progress):
    """Only rank accelerator routes for a public, fixed, digest-verified asset."""
    url, size = info["url"], info["size"]
    if dest.exists() or dest.is_symlink():
        raise FileExistsError("下载目标已经存在")
    if not official_url(url) or not re.fullmatch(r"[a-f0-9]{64}", info["sha"]):
        raise ValueError("缺少官方来源或有效摘要")
    if not 0 < size <= 3 * 1024**3:
        raise ValueError("安装包大小无效")
    official = _official_routes(url, system_proxy(url))
    pool = list(official)
    if re.fullmatch(r"https://github\.com/[\w.-]+/[\w.-]+/releases/download/[\w.+-]+/[\w.+-]+", url):
        pool += [Route(h, "https://" + h + "/" + url, mirror=True) for h in _MIRRORS]
    if size >= MIB:
        progress(f"正在同时测试 {len(pool)} 条下载线路…")
        ranked = _rank(pool, size, progress)
        ranges = [r for r in ranked if r.ranged]
        official = [r for r in ranked if not r.mirror]
        for r in pool:
            if not r.mirror and not any(x.label == r.label for x in official):
                official.append(r)
        if ranked:
            try:
                if size >= 8*MIB and ranges and ranked[0].ranged:
                    _parallel(info, dest, progress, ranges)
                else:
                    _stream(ranked[0], size, dest, progress)
                if dest.stat().st_size == size and _valid_digest(dest, info["sha"]):
                    return
                raise NetworkFailure("下载摘要校验失败")
            except TRANSIENT + (NetworkFailure,) as exc:
                if isinstance(exc, urllib.error.HTTPError):
                    exc.close()
                dest.unlink(missing_ok=True)
                progress("分段或校验失败，改用官方线路重新获取")
                if ranges and any(r.mirror for r in ranges):
                    trusted = [r for r in ranges if not r.mirror]
                    if trusted:
                        try:
                            _parallel(info, dest, progress, trusted)
                            if _valid_digest(dest, info["sha"]):
                                return
                        except NetworkFailure:
                            pass
                        dest.unlink(missing_ok=True)
    download(url, dest, progress, size, expected=size, alternate=info.get("alternate"), routes=official)
