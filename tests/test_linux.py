import io, runpy, json, tempfile, unittest, zipfile, hashlib, os
from pathlib import Path
api = runpy.run_path(str(Path(__file__).resolve().parents[1]/'linux/__main__.py'),run_name='test_maa')

class LinuxUpdater(unittest.TestCase):
    def test_release_matrix(self):
        for project in api['PROJECTS']:
            for arch in ['aarch64','x86_64']:
                matches=[v for v in api['BUNDLED'] if v['name']==api['filename'](project,v['tag'],arch)]
                self.assertEqual(len(matches),1)
                self.assertRegex(matches[0]['sha'],r'^[a-f0-9]{64}$')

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
