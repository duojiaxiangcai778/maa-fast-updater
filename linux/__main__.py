#!/usr/bin/env python3
"""MAA Fast Updater. Run as your normal desktop user. Python 3.10+."""
from __future__ import annotations
import argparse, contextlib, hashlib, json, os, platform, re, shutil, stat
import subprocess, sys, tarfile, tempfile, threading, time, urllib.request, urllib.parse, zipfile
from pathlib import Path, PurePosixPath

VERSION = "1.3.2"
BASE = Path(os.environ.get("XDG_DATA_HOME") or Path.home()/".local/share") / "maa-fast-updater"
ARCH = {"amd64": "x86_64", "arm64": "aarch64"}.get(platform.machine().lower(),platform.machine().lower())
PROJECTS = {"maa": ("MAA 明日方舟", "MaaAssistantArknights/MaaAssistantArknights", "MAA"),
            "end": ("MaaEnd 终末地", "MaaEnd/MaaEnd", "MaaEnd"),
            "meow": ("MaaMeow 明日方舟", "Aliothmoon/MAA-Meow", "MaaMeow"),
            "end-apk": ("MaaEnd 终末地", "MaaEnd/MaaEnd", "MaaEnd-Android")}
NATIVE = ("maa","end")
RESOURCE_URL = "https://codeload.github.com/MaaAssistantArknights/MaaResource/zip/refs/heads/main"
# Official asset digests allow installation of these exact packages without network access.
BUNDLED = [
    {
        "tag": "v3.6.0",
        "name": "MaaEnd-android-arm64-v8a-v3.6.0.apk",
        "size": 305429886,
        "sha": "597578bd2e3f98c39c3c027404982cbfc69be3fd717f2e701a76ce8ac78515ef"
    },
    {
        "tag": "v3.6.0",
        "name": "MaaEnd-android-x86_64-v3.6.0.apk",
        "size": 310218959,
        "sha": "5014e72fae6f961948908c02df9847e5ab264cf67a9f48b96803c1b36105ec88"
    },
    {
        "tag": "v3.6.0",
        "name": "MaaEnd-linux-aarch64-v3.6.0.tar.gz",
        "size": 319707569,
        "sha": "bd12224ddb7aa0c39977d17c18358f38790d3282cd3daf78da148c287536a383"
    },
    {
        "tag": "v3.6.0",
        "name": "MaaEnd-linux-x86_64-v3.6.0.tar.gz",
        "size": 469355543,
        "sha": "3c9f402e218a6c5e03f2cf3cd72541a6d2e0ac522bb30fe0aa683e3e7a58972a"
    },
    {
        "tag": "v6.23.5",
        "name": "MAA-v6.23.5-linux-aarch64.tar.gz",
        "size": 238585200,
        "sha": "f184f67bedaa34163874e87dede11f920de207fc1e280f47e59e7503a742cff7"
    },
    {
        "tag": "v6.23.5",
        "name": "MAA-v6.23.5-linux-x86_64.tar.gz",
        "size": 240813496,
        "sha": "3b243ed60f089f5a1037e6e0c356b90daa9802defd7ec15b55e7f4e5b103ca5b"
    },
    {
        "tag": "v0.30.2",
        "name": "MaaMeow-v0.30.2-arm64-v8a.apk",
        "size": 207181407,
        "sha": "9503a33fc7aea83f0e80e403fb40686de933e1f002d693804db45cc2b6005237"
    },
    {
        "tag": "v0.30.2",
        "name": "MaaMeow-v0.30.2-x64.apk",
        "size": 210161410,
        "sha": "aae033c409b914e447f2365828474416343d076a2ec853714861efa17a0df324"
    }
]
LIMIT = 3 * 1024**3

def verify_path(name):
    p = PurePosixPath(name)
    if not p.parts or p.is_absolute() or ".." in p.parts or "\\" in name or ":" in name or "\0" in name:
        raise ValueError("压缩包包含不安全的路径")
    return p

def filename(k, tag, arch=None):
    arch = arch or ARCH
    if arch not in ("aarch64","x86_64"): raise ValueError("支持 ARM64 和 x86-64")
    if not re.fullmatch(r"v?[0-9][0-9A-Za-z.+-]{0,63}",tag): raise ValueError("版本号无效")
    return {"maa":f"MAA-{tag}-linux-{arch}.tar.gz", "end":f"MaaEnd-linux-{arch}-{tag}.tar.gz",
            "meow":f"MaaMeow-{tag}-"+("arm64-v8a" if arch=="aarch64" else "x64")+".apk",
            "end-apk":"MaaEnd-android-"+("arm64-v8a" if arch=="aarch64" else "x86_64")+f"-{tag}.apk"}[k]

def request(link):
    req=urllib.request.Request(link,headers={"User-Agent":"MAA-Fast-Updater/"+VERSION,"Accept":"*/*"})
    r=urllib.request.urlopen(req,timeout=35)
    if urllib.parse.urlsplit(r.geturl()).scheme!="https":
        r.close()
        raise ValueError("不接受非 HTTPS 下载")
    return r

def latest(k):
    repo=PROJECTS[k][1]
    with request("https://api.github.com/repos/"+repo+"/releases/latest") as r:
        obj=json.loads(r.read(4*1024**2))
    tag=obj["tag_name"]; name=filename(k,tag)
    for a in obj["assets"]:
        if a["name"]!=name: continue
        digest=a.get("digest") or ""
        if not re.fullmatch("sha256:[a-f0-9]{64}",digest): raise ValueError("官方没有提供 SHA-256，暂不安装")
        link=a["browser_download_url"]
        if link!=f"https://github.com/{repo}/releases/download/{tag}/{name}": raise ValueError("发布地址异常")
        return {"tag":tag,"name":name,"size":int(a["size"]),"sha":digest[7:],"url":link}
    raise ValueError("本次发布没有相符架构的文件")

def fetch(link, dest, progress, limit=LIMIT):
    with request(link) as r, dest.open("xb") as out:
        size=int(r.headers.get("Content-Length") or 0); done=0; last=0
        if size>limit:raise ValueError("下载包过大")
        while True:
            b=r.read(512*1024)
            if not b:break
            done+=len(b)
            if done>limit:raise ValueError("下载超过限制")
            out.write(b)
            if time.monotonic()-last>.45:
                progress(f"已下载 {done/1048576:.1f} MiB"+(f" / {size/1048576:.1f} MiB" if size else ""))
                last=time.monotonic()
        if not done or (size and done!=size):raise ValueError("下载不完整，原版本保持不变")

def sha(p):
    h=hashlib.sha256()
    with p.open("rb") as f:
        for b in iter(lambda:f.read(1024*1024),b""):h.update(b)
    return h.hexdigest()

def verify_asset(path, info, k):
    if info["name"]!=filename(k,info["tag"]) or path.stat().st_size!=info["size"] or sha(path)!=info["sha"]:
        raise ValueError("文件版本、架构或 SHA-256 校验失败")

def extract_native(archive, root, k):
    total=0; seen=set()
    with tarfile.open(archive,"r:gz") as tf:
        for e in tf:
            if e.isdir() and e.name in (".","./"):continue
            p=verify_path(e.name); q=root/p
            if e.isdir():
                q.mkdir(parents=True,exist_ok=True);continue
            if not e.isfile() or p in seen or e.size<0 or e.size>LIMIT or len(seen)>90000:
                raise ValueError("不支持的压缩包内容")
            total+=e.size
            if total>LIMIT:raise ValueError("展开大小超过限制")
            seen.add(p);q.parent.mkdir(parents=True,exist_ok=True)
            with tf.extractfile(e) as src,q.open("xb") as f:shutil.copyfileobj(src,f,1024*512)
            q.chmod(0o755 if e.mode&0o111 else 0o644)
    required=("maa","libMaaCore.so","resource/version.json") if k=="maa" else ("interface.json","agent/go-service","agent/cpp-algo")
    if not all((root/item).is_file() for item in required):raise ValueError("本体文件不完整")
    for binary in (("maa","libMaaCore.so") if k=="maa" else ("agent/go-service","agent/cpp-algo")):
        with (root/binary).open("rb") as f: hdr=f.read(20)
        if hdr[:4]!=b"\x7fELF" or int.from_bytes(hdr[18:20],"little")!={"aarch64":183,"x86_64":62}[ARCH]:
            raise ValueError("二进制架构不符")

def directory(k):return BASE/PROJECTS[k][2]
def state(k):
    try:
        data=json.loads((directory(k)/".maa-fast.json").read_text())
        return data if data.get("project")==k else {}
    except (OSError,ValueError):return {}

def resource_stamp(root):
    try:return str(json.loads((root/"resource/version.json").read_bytes())["last_updated"])
    except (OSError,KeyError,ValueError):return ""

def write_state(root,k,tag):
    (root/".maa-fast.json").write_text(json.dumps({"project":k,"tag":tag,"platform":ARCH,
        "resource":resource_stamp(root) if k=="maa" else ""}),encoding="utf-8")

def ensure_target(k):
    target=directory(k)
    if target.is_symlink() or (target.exists() and not state(k)):
        raise ValueError("同名目录不是本工具管理的安装，已保护原文件")
    if target.exists() and any(p.is_symlink() for p in target.rglob("*")):
        raise ValueError("安装目录包含链接，请先检查")
    if Path("/proc").exists():
        for pid in Path("/proc").glob("[0-9]*"):
            try:
                exe=Path(os.readlink(pid/"exe"))
                if exe.is_relative_to(target):raise ValueError("请先关闭正在运行的目标程序")
            except OSError:pass
    return target

def swap(new, final):
    old=new.parent/"previous"
    if final.exists():final.rename(old)
    try:new.rename(final)
    except BaseException:
        if old.exists():old.rename(final)
        raise

@contextlib.contextmanager
def workspace():
    import fcntl
    if os.geteuid()==0:raise RuntimeError("请使用普通用户运行")
    BASE.mkdir(parents=True,exist_ok=True,mode=0o700)
    with (BASE/".lock").open("a") as f:
        try:fcntl.flock(f,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError: raise RuntimeError("已有更新任务正在进行")
        with tempfile.TemporaryDirectory(prefix=".stage-",dir=BASE) as d:yield Path(d)

def install_native(k, path, info, temp, progress):
    final=ensure_target(k)
    new=temp/"new";new.mkdir()
    progress("校验通过，正在展开完整包")
    extract_native(path,new,k)
    if final.exists():
        for name in ("config","config.json","settings.json","user","userdata","profiles","cache","logs","debug","data","custom"):
            keep=final/name
            if keep.is_dir():shutil.copytree(keep,new/name,dirs_exist_ok=True)
            elif keep.is_file():shutil.copy2(keep,new/name)
        if k=="maa" and resource_stamp(final)>resource_stamp(new):
            shutil.copytree(final/"resource",new/"resource",dirs_exist_ok=True)
    write_state(new,k,info["tag"])
    ensure_target(k);swap(new,final)
    return info["tag"]+" 已安装 · "+str(final)

def resources(archive, temp):
    final=ensure_target("maa")
    if not state("maa"):raise ValueError("请先安装 Linux 版 MAA")
    new=temp/"new";shutil.copytree(final,new)
    top="MaaResource-main/resource/";seen=set();total=0
    with zipfile.ZipFile(archive) as z:
        for e in z.infolist():
            if not e.filename.startswith(top) or e.is_dir():continue
            p=verify_path(e.filename[len(top):])
            if p in seen or stat.S_ISLNK(e.external_attr>>16) or len(seen)>90000:raise ValueError("资源条目无效")
            total+=e.file_size;seen.add(p)
            if total>1024**3:raise ValueError("资源包展开过大")
            dest=new/"resource"/p;dest.parent.mkdir(parents=True,exist_ok=True)
            with z.open(e) as f,dest.open("wb") as out:shutil.copyfileobj(f,out)
    stamp=resource_stamp(new)
    if PurePosixPath("version.json") not in seen or len(seen)<2 or not re.match(r"\d{4}-\d\d-\d\d",stamp):
        raise ValueError("资源版本信息无效")
    if stamp<resource_stamp(final):raise ValueError("拒绝用旧资源覆盖新版本")
    write_state(new,"maa",state("maa")["tag"])
    ensure_target("maa");swap(new,final)
    return f"资源 {stamp} · 已核验 {len(seen)} 个文件"

def install_android(k,p,info):
    exe=shutil.which("droidloomctl")
    if not exe:raise RuntimeError("该系统未安装 Droidloom")
    result=subprocess.run([exe,"install",str(p)],capture_output=True,timeout=300)
    if result.returncode:raise RuntimeError("Droidloom 拒绝安装，请检查签名、版本和可用空间")
    return info["tag"]+" 已交由 Droidloom 安装，原应用数据保留"

def run(k,action,progress=print,offline=None):
    if action=="check":
        info=latest(k)
        installed=state(k).get("tag","未安装") if k in NATIVE else "由安卓管理"
        return f"本机 {installed}　官方 {info['tag']}　{info['size']/1048576:.1f} MiB"
    with workspace() as tmp:
        if action=="resources":
            if k not in ("maa","meow"):raise ValueError("该应用的资源随本体更新")
            z=tmp/"resource.zip";fetch(RESOURCE_URL,z,progress,200*1024**2)
            if k == "meow":
                progress("请确认本次 Linux 管理员授权，正在比对 MaaMeow 资源")
                if zipfile.is_zipfile(sys.argv[0]):
                    with zipfile.ZipFile(sys.argv[0]) as bundle:
                        helper = bundle.read("meow.py").decode()
                else:
                    helper = Path(__file__).with_name("meow.py").read_text(encoding="utf8")
                with z.open("rb") as payload:
                    result = subprocess.run(["/usr/bin/pkexec","/usr/bin/python3","-ISB","-c",helper],
                                            stdin=payload, capture_output=True, timeout=240)
                if result.returncode:
                    raise RuntimeError(result.stderr.decode(errors="replace").strip()[-220:] or "已取消授权，资源保持不变")
                return result.stdout.decode().strip()
            return resources(z,tmp)
        if offline:
            p=Path(offline)
            info=next((v for v in BUNDLED if v["name"]==p.name and v["name"]==filename(k,v["tag"])),None)
            if not info:raise ValueError("离线包必须是本版本记录的官方原名文件")
            local=tmp/info["name"];shutil.copyfile(p,local);p=local
        else:
            info=latest(k);p=tmp/info["name"]
            if k in NATIVE and state(k).get("tag")==info["tag"] and state(k).get("platform")==ARCH:
                return info["tag"]+" 已是当前版本"
            fetch(info["url"],p,progress,info["size"])
        progress("正在核对官方 SHA-256")
        verify_asset(p,info,k)
        if k in NATIVE:return install_native(k,p,info,tmp,progress)
        progress("正在通过 Droidloom 安装 APK")
        return install_android(k,p,info)

def launch_event(message):
    # Keep only bounded startup diagnostics. Do not record command lines or URLs.
    try:
        logdir = Path(os.getenv("XDG_STATE_HOME") or Path.home()/".local/state")/"maa-fast-updater"
        logdir.mkdir(mode=0o700, parents=True, exist_ok=True)
        path = logdir/"startup.log"
        flags = os.O_WRONLY | os.O_CREAT | os.O_APPEND | getattr(os, "O_NOFOLLOW", 0)
        with os.fdopen(os.open(path, flags, 0o600), "a", encoding="utf8") as log:
            if os.fstat(log.fileno()).st_size > 65536:
                log.truncate(0)
            log.write(time.strftime("%Y-%m-%d %H:%M:%S ") + message + "\n")
    except OSError:
        pass

def gui():
    if shutil.which("droidloomctl") or "denial" in os.getenv("XDG_CURRENT_DESKTOP", "").lower():
        os.environ.setdefault("GSK_RENDERER", "cairo")
    launch_event("start renderer=" + os.getenv("GSK_RENDERER", "auto")[:20])
    try:
        import gi
        gi.require_version("Gtk","4.0")
        from gi.repository import Gtk, GLib, Gio, Gdk
    except (ImportError,ValueError):
        launch_event("GTK 4 unavailable")
        print("图形界面需要 GTK 4 和 PyGObject，也可使用 --help 中的命令。",file=sys.stderr)
        return 2
    class Updater(Gtk.Application):
        def __init__(self):
            super().__init__(application_id="com.jinjin.MaaFast",flags=Gio.ApplicationFlags(0))
            self.busy=False
        def do_activate(self):
            try:
                self.show_main()
            except Exception as exc:
                import traceback
                frames = traceback.extract_tb(exc.__traceback__)
                launch_event("activation failed " + type(exc).__name__ + " at " +
                             ",".join(frame.name + "@" + str(frame.lineno) for frame in frames[-4:]))
                self.quit()
                raise
        def show_main(self):
            existing = self.get_active_window() or next(iter(self.get_windows()), None)
            if existing:
                launch_event("reactivate")
                existing.unminimize()
                existing.present()
                return
            self.win=Gtk.ApplicationWindow(application=self,title="MAA 秒更")
            self.win.set_default_size(840,590)
            self.win.connect("close-request",self.closing)
            css=Gtk.CssProvider()
            style=b"""
            .maacard {border:1px solid alpha(currentColor,0.17);border-radius:18px;padding:19px;background:alpha(currentColor,0.035);}
            .maatitle {font-weight:800;font-size:26px;} .maahead {font-weight:700;font-size:18px;}
            .maasub {opacity:0.8;} .maabtn {border-radius:11px;padding:9px 16px;font-weight:600;}
            .maastatus {padding:13px 16px;border-radius:12px;background:alpha(@theme_selected_bg_color,0.13);}
            """
            css.load_from_data(style)
            Gtk.StyleContext.add_provider_for_display(Gdk.Display.get_default(),css,Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
            outer=Gtk.ScrolledWindow();outer.set_policy(Gtk.PolicyType.NEVER,Gtk.PolicyType.AUTOMATIC)
            box=Gtk.Box(orientation=Gtk.Orientation.VERTICAL,spacing=15)
            for side in ("top","bottom","start","end"):getattr(box,"set_margin_"+side)(24)
            outer.set_child(box);self.win.set_child(outer)
            head=Gtk.Box(spacing=10)
            head.append(self.label("MAA 秒更","maatitle",True))
            head.append(self.label("Linux  ·  "+ARCH+"  ·  "+VERSION,"maasub"));box.append(head)
            row=Gtk.Box(spacing=12);box.append(row)
            row.append(self.label("安装环境","maahead"))
            self.mode=Gtk.DropDown.new_from_strings(["Linux 原生","Droidloom 安卓"])
            self.mode.set_hexpand(True)
            if shutil.which("droidloomctl"):self.mode.set_selected(1)
            self.mode.connect("notify::selected",self.change)
            row.append(self.mode)
            self.dest=self.label("","maasub",True);box.append(self.dest)
            self.rows=Gtk.Box(orientation=Gtk.Orientation.VERTICAL,spacing=12);box.append(self.rows)
            self.status=self.label("检查版本不会安装软件。更新前请先退出目标应用。","maastatus",True)
            self.status.set_selectable(True);box.append(self.status)
            self.bar=Gtk.ProgressBar();self.bar.set_visible(False);box.append(self.bar)
            self.hint=self.label("","maasub",True);box.append(self.hint)
            self.win.connect("map", lambda *_: launch_event("mapped"))
            self.change()
            self.win.present()
        def label(self,text,cls,expand=False):
            t=Gtk.Label(label=text,xalign=0);t.set_wrap(True);t.set_hexpand(expand);t.add_css_class(cls);return t
        def closing(self,*_):
            if self.busy:self.status.set_text("正在写入或下载，请等任务完成后关闭。")
            return self.busy
        def change(self,*_):
            while self.rows.get_first_child():self.rows.remove(self.rows.get_first_child())
            android=self.mode.get_selected()==1
            self.dest.set_text("下载官方 APK，校验后交给 Droidloom 安装。" if android else "安装位置  "+str(BASE))
            self.hint.set_text("退出 MaaMeow 后点更新资源，按提示授权一次 Linux 管理员。无需安卓 Root。MaaEnd 资源随 APK 更新。" if android else "仅管理本工具安装的副本。MAA 为原生命令行与资源包，MaaEnd 为官方 Linux 运行包。不会修改 Android 数据。")
            for k in (("meow","end-apk") if android else NATIVE):
                a=Gtk.Box(orientation=Gtk.Orientation.VERTICAL,spacing=10);a.add_css_class("maacard")
                heading=Gtk.Box(spacing=12);heading.append(self.label(PROJECTS[k][0],"maahead",True))
                st=state(k)
                heading.append(self.label(("由安卓管理" if android else st.get("tag","未安装")),"maasub"));a.append(heading)
                controls=Gtk.Box(spacing=9)
                actions=[("检查版本","check"),("安装或更新","install")]
                if k in ("maa","meow"):actions.append(("更新资源","resources"))
                for txt,act in actions:
                    btn=Gtk.Button(label=txt);btn.add_css_class("maabtn")
                    if act=="install":btn.add_css_class("suggested-action")
                    btn.connect("clicked",self.start,k,act);controls.append(btn)
                a.append(controls)
                if k=="maa" and st.get("resource"):a.append(self.label("资源  "+st["resource"],"maasub"))
                self.rows.append(a)
        def start(self,btn,k,act):
            if self.busy:return
            self.busy=True;self.hold();self.mode.set_sensitive(False);self.rows.set_sensitive(False)
            self.bar.set_visible(True);self.bar.pulse()
            self.status.set_text("正在查询官方发布信息…")
            def msg(t):
                def put():self.status.set_text(t);self.bar.pulse();return False
                GLib.idle_add(put)
            def finish(t):
                self.status.set_text(t);self.busy=False;self.release();self.bar.set_visible(False)
                self.rows.set_sensitive(True);self.mode.set_sensitive(True);self.change();return False
            def work():
                try:t=run(k,act,msg)
                except Exception as exc:t="操作未完成 · "+str(exc)[:250]
                GLib.idle_add(finish,t)
            threading.Thread(target=work,daemon=False).start()
    GLib.set_prgname("maa-fast-linux")
    GLib.set_application_name("MAA 秒更")
    return Updater().run([sys.argv[0]])

def main():
    parser=argparse.ArgumentParser(description="MAA 秒更 · Linux 原生与 Droidloom")
    parser.add_argument("--version",action="version",version=VERSION)
    parser.add_argument("action",nargs="?",choices=["check","install","resources","status"])
    parser.add_argument("project",nargs="?",choices=PROJECTS,default="maa")
    parser.add_argument("--offline",type=Path,help="已记录官方摘要的原名安装包")
    args=parser.parse_args()
    if not args.action:return gui()
    if args.offline and args.action!="install":parser.error("--offline 仅用于 install")
    if args.action=="status":
        print(json.dumps({k:state(k) for k in NATIVE},ensure_ascii=False));return 0
    try:print(run(args.project,args.action,offline=args.offline));return 0
    except Exception as ex:print("操作未完成 · "+str(ex),file=sys.stderr);return 1

if __name__=="__main__":sys.exit(main())
