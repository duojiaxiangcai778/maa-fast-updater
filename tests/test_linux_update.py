"""Offline regression tests for the Linux and Droidloom updater."""
import hashlib
import io
import os
from pathlib import Path
import runpy
import sys
import tempfile
import threading
import unittest
from unittest.mock import Mock, patch

ROOT = Path(__file__).resolve().parents[1]
app = runpy.run_path(str(ROOT / "linux/__main__.py"), run_name="test_update")
transfer = app["transfer"]
meow = runpy.run_path(str(ROOT / "linux/meow.py"), run_name="test_resources")
URL = "https://github.com/test/app/releases/download/v1.2/app.apk"
PROXY = "http://127.0.0.1:7890"


def response(body=b"", status=200, headers=None, url=URL):
    item = io.BytesIO(body)
    item.status = status
    item.headers = headers or {}
    item.geturl = lambda: url
    return item


class Routes(unittest.TestCase):
    def test_desktop_manual_proxy_without_environment_variables(self):
        values = {("", "mode"): "manual", (".https", "host"): "127.0.0.1",
                  (".https", "port"): "7890"}
        transfer._desktop_proxy.cache_clear()
        self.addCleanup(transfer._desktop_proxy.cache_clear)
        with patch.object(sys, "platform", "linux"), \
                patch.object(transfer.urllib.request, "getproxies_environment", return_value={}), \
                patch.object(transfer, "_setting", side_effect=lambda s, k: values[s, k]):
            self.assertEqual(transfer.system_proxy(URL), PROXY)

    def test_desktop_none_and_unsupported_values(self):
        with patch.object(sys, "platform", "linux"), \
                patch.object(transfer, "_setting", return_value="none") as get:
            self.assertIsNone(transfer._desktop_proxy.__wrapped__(0))
            get.assert_called_once_with("", "mode")
        with patch.object(sys, "platform", "linux"), \
                patch.object(transfer, "_setting", side_effect=["manual", "127.0.0.1", "70000", ""]):
            self.assertIsNone(transfer._desktop_proxy.__wrapped__(1))

    def test_environment_and_no_proxy(self):
        with patch.object(transfer.urllib.request, "getproxies_environment",
                          return_value={"https": PROXY, "no": "github.com"}):
            self.assertIsNone(transfer.system_proxy(URL))
        with patch.object(transfer.urllib.request, "getproxies_environment",
                          return_value={"https": PROXY}):
            self.assertEqual(transfer.system_proxy(URL), PROXY)

    def test_probes_overlap_and_sort_by_speed(self):
        routes = transfer._official_routes(URL, PROXY)
        routes.append(transfer.Route("mirror", "https://gh-proxy.org/"+URL, mirror=True))
        barrier = threading.Barrier(3, timeout=1.5)
        def sample(route, total, deadline):
            barrier.wait()
            route.speed = {"官方直连": 10, "系统代理": 90, "mirror": 50}[route.label]
            return route
        reports = []
        with patch.object(transfer, "_sample", side_effect=sample):
            ranked = transfer._rank(routes, 1024, reports.append)
        self.assertEqual([x.label for x in ranked], ["系统代理", "mirror", "官方直连"])
        self.assertNotIn("127.0.0.1", reports[0])
        self.assertNotIn("https://", reports[0])

    def test_deadline_does_not_wait_for_stalled_host(self):
        release = threading.Event()
        def sample(route, total, deadline):
            if route.proxy:
                release.wait(2)
                return None
            route.speed = 28
            return route
        try:
            with patch.object(transfer, "_sample", side_effect=sample), \
                    patch.object(transfer, "_PROBE_WINDOW", .25):
                start = transfer.time.monotonic()
                rows = transfer._rank(transfer._official_routes(URL, PROXY), 10, lambda _: None)
                self.assertLess(transfer.time.monotonic()-start, 1.5)
                self.assertEqual([r.label for r in rows], ["官方直连"])
        finally:
            release.set()

    def test_only_official_redirect_is_reused_and_never_logged(self):
        cdn = "https://release-assets.githubusercontent.com/test?private=temporary"
        body = b"PK\x03\x04" + bytes(65532)
        r = response(body, 206, {"Content-Range": "bytes 0-65535/65536"}, cdn)
        route = transfer.Route("系统代理", URL, PROXY)
        with patch.object(transfer, "_open", return_value=r):
            transfer._sample(route, len(body), transfer.time.monotonic()+1)
        self.assertTrue(route.ranged)
        self.assertEqual(route.url, cdn)
        self.assertNotIn("temporary", repr(route))
        self.assertNotIn("127.0.0.1", repr(route))
        self.assertFalse(transfer.official_url("https://release-assets.githubusercontent.com.other.org/x"))
        with self.assertRaises(transfer.NetworkFailure):
            transfer.NoRedirect().redirect_request(None, None, 302, "", {}, cdn)

    def test_invalid_range_compression_html_and_eof(self):
        bad = ({"Content-Range": "bytes 1-4/10"}, {"Content-Range": "bytes 0-3/20"},
               {"Content-Range": "bytes 0-3/10", "Content-Length": "3"},
               {"Content-Range": "bytes 0-3/10", "Content-Encoding": "gzip"})
        for h in bad:
            with self.assertRaises(transfer.NetworkFailure):
                transfer._validate(response(b"test", 206, h), 10, 0, 3)
        with patch.object(transfer, "_open", return_value=response(b"<html>"*10000)):
            with self.assertRaises(transfer.NetworkFailure):
                transfer._sample(transfer.Route("direct", URL), 60000, transfer.time.monotonic()+2)
        with patch.object(transfer, "_open", return_value=response(
                b"", 206, {"Content-Range": "bytes 0-3/4"})):
            with self.assertRaises(TimeoutError):
                transfer._segment(transfer.Route("direct", URL), 4, 0, 3, threading.Event(), True)

    def test_dynamic_blocks_retry_only_failed_offset(self):
        payload = bytes((x*7) % 251 for x in range(70017))
        routes = transfer._official_routes(URL, PROXY)
        calls, messages = [], []
        def segment(route, total, start, stop, cancel, can_switch):
            calls.append((start, route.label))
            if start == 0 and route.proxy:
                raise TimeoutError()
            return payload[start:stop+1]
        with tempfile.TemporaryDirectory() as td, patch.object(transfer, "_BLOCK", 8192), \
                patch.object(transfer, "_segment", side_effect=segment):
            dest = Path(td)/"result"
            transfer._parallel({"size": len(payload)}, dest, messages.append, routes)
            self.assertEqual(dest.read_bytes(), payload)
        self.assertEqual(len(calls), 10)
        self.assertEqual([label for i, label in calls if i == 0], ["系统代理", "官方直连"])
        self.assertEqual(messages[-1].fraction, 1)
        self.assertIn("MiB/s", messages[-1])

    def test_corrupt_mirror_retries_only_official_verified_source(self):
        n = 8*transfer.MIB
        correct = b"Y"*n
        info = {"url": URL, "size": n, "sha": hashlib.sha256(correct).hexdigest()}
        routes = [transfer.Route("gh-proxy.com", "https://gh-proxy.com/"+URL, mirror=True, ranged=True),
                  transfer.Route("官方直连", URL, ranged=True)]
        attempts = []
        def parallel(info, dest, progress, order):
            attempts.append([r.label for r in order])
            self.assertFalse(dest.exists())
            dest.write_bytes(b"wrong" if order[0].mirror else correct)
        with tempfile.TemporaryDirectory() as td, patch.object(transfer, "_rank", return_value=routes), \
                patch.object(transfer, "_parallel", side_effect=parallel), \
                patch.object(transfer, "download") as single:
            p = Path(td)/"file"
            transfer.package(info, p, lambda _: None)
            self.assertEqual(p.read_bytes(), correct)
            self.assertEqual(attempts, [["gh-proxy.com", "官方直连"], ["官方直连"]])
            single.assert_not_called()

    def test_moving_resource_uses_only_official_routes_and_restarts(self):
        def rank(routes, total, progress):
            self.assertIsNone(total)
            self.assertEqual([r.label for r in routes], ["系统代理", "官方直连"])
            self.assertFalse(any(r.mirror for r in routes))
            return routes
        with tempfile.TemporaryDirectory() as td, patch.object(transfer, "system_proxy", return_value=PROXY), \
                patch.object(transfer, "_rank", side_effect=rank), \
                patch.object(transfer.time, "sleep"), \
                patch.object(transfer, "request", side_effect=[
                    response(b"incomplete", 200, {"Content-Length": "15"}), response(b"new")]) as req:
            p = Path(td)/"resource.zip"
            transfer.download(app["RESOURCE_URL"], p, lambda _: None, 1024)
            self.assertEqual(p.read_bytes(), b"new")
            self.assertEqual([c.kwargs["proxy"] for c in req.call_args_list], [PROXY, None])
            self.assertNotIn("Range", req.call_args.kwargs["extra"])

    def test_official_digest_is_bound_to_exact_release_asset(self):
        public = "https://github.com/test/app/releases/"
        html = ('<li><a href="/test/app/releases/download/v1.2/wrong.apk"></a>sha256:' + "f"*64 +
                '</li><li><a href="/test/app/releases/download/v1.2/app.apk"></a>sha256:' + "c"*64 + "</li>")
        with patch.object(transfer, "request", side_effect=[
                response(html.encode()), response(b"P", 206, {"Content-Range": "bytes 0-0/13579"})]):
            info = transfer._public_asset(public, "v1.2", "app.apk")
            self.assertEqual(info["sha"], "c"*64)
            self.assertEqual(info["size"], 13579)
        with patch.object(transfer, "request", return_value=response(html.encode())):
            with self.assertRaises(transfer.NetworkFailure):
                transfer._public_asset(public, "v1.2", "missing.apk")

    def test_no_signed_url_or_metadata_sent_to_mirrors(self):
        def inspect(routes, total, progress):
            self.assertTrue(all(not r.mirror for r in routes))
            return []
        with tempfile.TemporaryDirectory() as td, patch.object(transfer, "_rank", side_effect=inspect), \
                patch.object(transfer, "download") as fallback:
            info = {"url": URL+"?key=temporary", "size": 2*transfer.MIB, "sha": "9"*64}
            transfer.package(info, Path(td)/"app", lambda _: None)
            fallback.assert_called_once()
            with self.assertRaises(ValueError):
                transfer.package(dict(info, sha=""), Path(td)/"app", lambda _: None)


class LiveReplacement(unittest.TestCase):
    def test_running_droidloom_app_is_installed_in_place(self):
        fn = app["install_android"]
        env = fn.__globals__
        with patch.object(env["shutil"], "which", return_value="/usr/bin/droidloomctl"), \
                patch.dict(env, {"android_version": lambda k: "v3.7.0"}), \
                patch.object(env["subprocess"], "run", return_value=Mock(
                    stdout=b'{"ok":true}', returncode=0)) as cmd:
            self.assertIn("3.7.0", fn("end-apk", "/tmp/verified.apk", {"tag":"v3.7.0"}))
            self.assertEqual(cmd.call_count, 1)
            self.assertEqual(cmd.call_args.args[0],
                             ["/usr/bin/droidloomctl", "install", "--json", "/tmp/verified.apk"])

    def test_install_version_mismatch_detected(self):
        fn = app["install_android"]
        env = fn.__globals__
        with patch.object(env["shutil"], "which", return_value="/bin/droidloomctl"), \
                patch.dict(env, {"android_version": lambda k: "v3.6.0"}), \
                patch.object(env["subprocess"], "run", return_value=Mock(
                    stdout=b'{"ok":true}', returncode=0)):
            with self.assertRaisesRegex(RuntimeError, "安装后的版本"):
                fn("end-apk", "file.apk", {"tag":"v3.7.0"})

    def test_concurrent_resource_writer_is_preserved(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            meow["commit"](b"old", root)
            p = root/"files/maa/ro/maa_overlay.pak"
            before = meow["_identity"](p.stat())
            p.write_bytes(b"written by app")
            with self.assertRaisesRegex(ValueError, "保留现有版本"):
                meow["commit"](b"stale update", root, expected=before)
            self.assertEqual(p.read_bytes(), b"written by app")
            self.assertFalse((p.parent/".maa-update-incoming").exists())

    @unittest.skipUnless(os.name == "posix", "Linux open-file replacement")
    def test_open_resource_reader_survives_update(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            meow["commit"](b"first", root)
            p = root/"files/maa/ro/maa_overlay.pak"
            with p.open("rb") as active:
                meow["commit"](b"second", root, expected=meow["_identity"](p.stat()))
                self.assertEqual(active.read(), b"first")
                self.assertEqual(p.read_bytes(), b"second")

    @unittest.skipUnless(os.name == "posix", "Linux directory exchange")
    def test_managed_tree_can_be_updated_with_open_files(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            final, new = root/"current", root/"staging/new"
            final.mkdir()
            new.mkdir(parents=True)
            (final/"binary").write_bytes(b"running")
            (new/"binary").write_bytes(b"updated")
            with (final/"binary").open("rb") as active:
                app["swap"](new, final)
                self.assertEqual(active.read(), b"running")
                self.assertEqual((final/"binary").read_bytes(), b"updated")
