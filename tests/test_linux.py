import io, runpy, json, tempfile, unittest, zipfile, hashlib, os
from pathlib import Path
api = runpy.run_path(str(Path(__file__).resolve().parents[1]/'linux/__main__.py'),run_name='test_maa')

class LinuxUpdater(unittest.TestCase):
    def test_open_android_uses_selected_package_and_requires_confirmation(self):
        from unittest.mock import Mock, patch
        env = api["open_android"].__globals__
        with patch.object(env["shutil"], "which", return_value="/usr/bin/droidloomctl"), \
             patch.object(env["subprocess"], "run", return_value=Mock(returncode=0, stdout=b'{"ok":true}')) as cmd:
            api["open_android"]("meow")
            self.assertEqual(cmd.call_args.args[0],
                ["/usr/bin/droidloomctl", "launch", "com.aliothmoon.maameow", "--json"])
            with self.assertRaises(ValueError):
                api["open_android"]("maa")
            cmd.return_value=Mock(returncode=0, stdout=b'{"ok":false}')
            with self.assertRaises(RuntimeError):
                api["open_android"]("end-apk")
            self.assertEqual(cmd.call_count,2)

    def test_cli_does_not_require_gtk(self):
        import sys
        from unittest.mock import patch
        with patch.dict(sys.modules, {"gi": None, "maa_view": None}):
            local=runpy.run_path(str(Path(__file__).resolve().parents[1]/"linux/__main__.py"),run_name="cli_smoke")
            self.assertIn("run",local)
            self.assertIn("gui",local)

    def test_interrupted_workspace_is_reused(self):
        with tempfile.TemporaryDirectory() as td:
            base=Path(td)
            unrelated=base/".stage-old"; unrelated.mkdir()
            (unrelated/"mine").write_text("untouched")
            for n in range(6):
                stage=api["owned_stage"](base)
                self.assertEqual({p.name for p in stage.iterdir()},{".owner"})
                (stage/"resource.zip").write_bytes(b"incomplete")
            self.assertEqual((unrelated/"mine").read_text(),"untouched")
            self.assertEqual(len(list(base.glob(".stage-*"))),2)

    def test_unowned_or_recoverable_workspace_preserved(self):
        with tempfile.TemporaryDirectory() as td:
            base=Path(td)
            stage=base/".stage-current";stage.mkdir()
            with self.assertRaises(RuntimeError):api["owned_stage"](base)
            stage.rmdir();stage=api["owned_stage"](base)
            previous=stage/"previous";previous.mkdir()
            (previous/"settings.json").write_text("keep")
            with self.assertRaises(RuntimeError):api["owned_stage"](base)
            self.assertEqual((previous/"settings.json").read_text(),"keep")

    @unittest.skipUnless(os.name=="posix","Linux file locking")
    def test_locked_workspace_and_unfinished_rollback(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as td, patch.dict(api["run"].__globals__, {"BASE":Path(td)}):
            with api["workspace"]() as stage:
                with self.assertRaises(RuntimeError):
                    with api["workspace"]():pass
            self.assertFalse(stage.exists())
            with self.assertRaises(OSError):
                with api["workspace"]() as stage:
                    (stage/"previous").mkdir()
                    raise OSError("failed rollback")
            self.assertTrue((stage/"previous").is_dir())

    def test_release_matrix(self):
        for project in api['PROJECTS']:
            for arch in ['aarch64','x86_64']:
                matches=[v for v in api['BUNDLED'] if v['name']==api['filename'](project,v['tag'],arch)]
                self.assertTrue(matches)
                self.assertEqual(len(matches),len({x['tag'] for x in matches}))
                for item in matches:
                    self.assertRegex(item['sha'],r'^[a-f0-9]{64}$')
                    self.assertGreater(item['size'],0)
                if project in ("end","end-apk"):
                    self.assertIn("v3.7.0",{x['tag'] for x in matches})

    def test_unsafe_paths(self):
        for name in ('/etc/passwd','../a','foo/../../file','C:/temp',r'a\b',''):
            with self.assertRaises(ValueError):api['verify_path'](name)

    def test_checksum(self):
        fn=api['verify_asset']
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as td, patch.dict(fn.__globals__, {'ARCH':'aarch64'}):
            p=Path(td)/'sample';p.write_bytes(b'good')
            info=dict(tag='v1.0',size=4,sha=hashlib.sha256(b'good').hexdigest(),name=api['filename']('maa','v1.0'))
            fn(p,info,'maa')
            p.write_bytes(b'evil')
            with self.assertRaises(ValueError):fn(p,info,'maa')

    def test_merge_and_rollback(self):
        f=api['resources'];g=f.__globals__;old=g['BASE']
        try:
            with tempfile.TemporaryDirectory() as td:
                g['BASE']=Path(td)
                dest=g['directory']('maa');dest.mkdir();(dest/'resource').mkdir()
                (dest/'resource/version.json').write_text('{"last_updated":"2026-01-01"}')
                (dest/'my-setting.txt').write_text('keep')
                g['write_state'](dest,'maa','v1.0')
                for i,(stamp,safe) in enumerate([('2026-02-01',True),('2026-01-01',False)]):
                    tmp=Path(td)/str(i);tmp.mkdir();archive=tmp/'resources.zip'
                    with zipfile.ZipFile(archive,'w') as z:
                        z.writestr('MaaResource-main/resource/version.json',json.dumps({'last_updated':stamp}))
                        z.writestr('MaaResource-main/resource/x','new')
                    if safe:f(archive,tmp)
                    else:
                        with self.assertRaises(ValueError):f(archive,tmp)
                    self.assertEqual(g['resource_stamp'](dest),'2026-02-01')
                    self.assertEqual((dest/'my-setting.txt').read_text(),'keep')
        finally:g['BASE']=old

    def test_unmanaged(self):
        g=api['ensure_target'].__globals__;old=g['BASE']
        try:
            with tempfile.TemporaryDirectory() as td:
                g['BASE']=Path(td);g['directory']('end').mkdir()
                with self.assertRaises(ValueError):g['ensure_target']('end')
        finally:g['BASE']=old

class MeowDelta(unittest.TestCase):
    def test_pack_round_trip_and_stale(self):
        from io import BytesIO
        m = runpy.run_path(str(Path(__file__).resolve().parents[1]/"linux/meow.py"))
        items = {"version.json": b"{}", "x/y.json": b"changed"*100, "a.onnx": b"model"}
        blob = m["encode"](items, "2026-12-19 00:00:01.000")
        f = BytesIO(blob)
        v, index = m["read_pack"](f, True)
        self.assertEqual(index["a.onnx"][2] % 16384, 0)
        self.assertEqual({n:m["unpack"](f,e) for n,e in index.items()}, items)
        with self.assertRaises(ValueError):
            m["encode"]({"../bad": b"x"}, v)
        with tempfile.TemporaryDirectory() as d:
            m["commit"](blob, Path(d))
            self.assertEqual((Path(d)/"files/maa/ro/maa_overlay.pak").read_bytes(),blob)
            stale=Path(d)/"files/maa/ro/.maa-update-incoming"
            stale.write_bytes(b"incomplete")
            m["commit"](blob, Path(d))
            self.assertFalse(stale.exists())


class StartupTests(unittest.TestCase):
    def test_bounded_launch_log(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as td, patch.dict(os.environ, {"XDG_STATE_HOME": td}):
            api["launch_event"]("start")
            api["launch_event"]("mapped")
            p = Path(td)/"maa-fast-updater/startup.log"
            self.assertEqual(len(p.read_text().splitlines()), 2)
            p.write_bytes(b"X"*70000)
            api["launch_event"]("reactivate")
            self.assertLess(p.stat().st_size, 100)
            self.assertIn("reactivate", p.read_text())

    def test_second_activation_reuses_window(self):
        import sys, types
        from unittest.mock import Mock, patch
        window = Mock()
        class App:
            def __init__(self, **kwargs):
                self.flags = kwargs["flags"]
            def get_active_window(self):
                return None
            def get_windows(self):
                return [window]
            def run(self, args):
                self.do_activate()
                return self.flags
        repo = types.ModuleType("gi.repository")
        repo.Gtk = types.SimpleNamespace(Application=App)
        repo.GLib = Mock()
        repo.Gdk = Mock()
        repo.Gio = types.SimpleNamespace(ApplicationFlags=int)
        gi = types.ModuleType("gi")
        gi.require_version = Mock()
        with tempfile.TemporaryDirectory() as td, patch.dict(sys.modules, {"gi": gi, "gi.repository": repo}), \
             patch.dict(os.environ, {"XDG_STATE_HOME": td, "XDG_CURRENT_DESKTOP": "Denial"}):
            os.environ.pop("GSK_RENDERER", None)
            self.assertEqual(api["gui"](), 0)
            self.assertEqual(os.environ["GSK_RENDERER"], "cairo")
            window.unminimize.assert_called_once()
            window.present.assert_called_once()

class TransferTests(unittest.TestCase):
    def setUp(self):
        from unittest.mock import patch
        self.m = api["transfer"]
        self.patch = patch
        p = patch.object(self.m.time, "sleep")
        p.start()
        self.addCleanup(p.stop)

    def response(self, data, status=200, hdr=None):
        r = io.BytesIO(data)
        r.headers = hdr or {}
        r.status = status
        return r

    def test_timeout_then_official_tag(self):
        m = self.m
        r = self.response(b"")
        r.geturl = lambda: "https://github.com/owner/app/releases/tag/v1.0"
        item = {"tag":"v1.0","name":"test.apk","size":2,"sha":"a"*64}
        with self.patch.object(m, "request", side_effect=[TimeoutError(), r]) as req:
            info = m.release("owner/app", lambda v:"test.apk", [item], lambda t:None)
            self.assertEqual(info["sha"],item["sha"])
            self.assertEqual(req.call_count,2)

    def test_reject_bad_cert_and_redirect(self):
        m = self.m
        with self.patch.object(m,"request",side_effect=m.urllib.error.URLError(m.ssl.SSLCertVerificationError())) as req:
            with self.assertRaisesRegex(ValueError,"证书"):
                m.release("owner/app",str,[],lambda t:None)
            self.assertEqual(req.call_count,1)
        for u in ("http://github.com/test","https://github.com.example.org/x","https://user@github.com/x"):
            self.assertFalse(m.official_url(u))

    def test_resume_restart_or_bad_range(self):
        m = self.m
        for status,hdr,content,valid in ((206,{"Content-Range":"bytes 2-3/4"},b"cd",True),
                                           (200,{},b"abcd",True),
                                           (206,{"Content-Range":"bytes 1-2/4"},b"bc",False)):
            r1=self.response(b"ab")
            r2=self.response(content,status,hdr)
            with tempfile.TemporaryDirectory() as td, self.patch.object(m,"request",side_effect=[r1,r2]) as req:
                p=Path(td)/"file"
                call=lambda:m.download("https://github.com/test",p,lambda t:None,4,expected=4)
                if valid:
                    call()
                    self.assertEqual(p.read_bytes(),b"abcd")
                else:
                    with self.assertRaisesRegex(ValueError,"续传位置"):call()
                self.assertEqual(req.call_args.kwargs["extra"]["Range"],"bytes=2-")

    def test_fallback_discards_corrupt_mirror(self):
        m=self.m
        info={"url":"https://github.com/a/b/releases/download/v1/a.apk","size":16777216,"sha":"0"*64}
        mirror=m.Route("gh-proxy.org","https://gh-proxy.org/"+info["url"],mirror=True,ranged=True)
        with tempfile.TemporaryDirectory() as td, self.patch.object(m,"_rank",return_value=[mirror]), \
             self.patch.object(m,"_segment",side_effect=lambda r,n,a,b,*args:b"X"*(b-a+1)), \
             self.patch.object(m,"download") as official:
            dest=Path(td)/"app"
            m.package(info,dest,lambda t:None)
            self.assertFalse(dest.exists())
            official.assert_called_once()

    def test_current_install_no_download(self):
        from contextlib import nullcontext
        from unittest.mock import Mock
        run = api["run"]
        with self.patch.dict(run.__globals__,{"workspace":lambda:nullcontext(None),
                "installed_tag":lambda k:"v1.2.3","latest":lambda k,p:{"tag":"v1.2.3"}}), \
             self.patch.object(self.m,"package") as dl:
            self.assertIn("无需下载",run("meow","install",lambda t:None))
            dl.assert_not_called()
        self.assertIn("跳过降级",api["version_state"]("v2.0","v1.9"))
        self.assertIsNone(api["version_state"]("v1.1","v1.2"))

    def test_unrelated_adb_never_queried(self):
        from unittest.mock import Mock
        g=api["android_version"].__globals__
        with self.patch.object(g["shutil"],"which",return_value="/bin/adb"), \
             self.patch.object(g["subprocess"],"run",return_value=Mock(stdout=b"other device product:phone model:X\n")) as cmd:
            self.assertIsNone(api["android_version"]("meow"))
            self.assertEqual(cmd.call_count,1)

    def test_install_response_checked(self):
        from unittest.mock import Mock
        g=api["install_android"].__globals__
        with self.patch.object(g["shutil"],"which",return_value="droidloomctl"), \
             self.patch.object(g["subprocess"],"run",return_value=Mock(stdout=b'{"ok":false}',returncode=0)):
            with self.assertRaisesRegex(RuntimeError,"未确认安装成功"):
                api["install_android"]("meow","a.apk",{"tag":"v1.2"})
