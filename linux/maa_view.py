"""Native GTK 4 presentation for the Linux and Droidloom update engines."""
from pathlib import Path
import subprocess
import sys
import threading
import zipfile

import gi
gi.require_version("Gtk", "4.0")
gi.require_version("Gdk", "4.0")
from gi.repository import Gdk, GLib, Gtk, Pango

CSS = b"""
window.maafast, window.maafast > decoration {background-color:#edf4ff;color:#142642;}
.maafast {font-family:"Noto Sans CJK SC","Noto Sans",sans-serif; font-size:14px;}
.maafast .masthead {background:#edf4ff; border:none;box-shadow:none;padding:16px 20px 9px;}
.maafast .masthead windowcontrols button {background:transparent;box-shadow:none;color:#445c7b;border:none;}
.maafast .masthead windowcontrols button:hover {background:#dce8fb;}
.maafast .title-text {font-size:26px;font-weight:900;letter-spacing:-0.5px;color:#142642;}
.maafast .subtitle {font-size:12px;font-weight:500;color:#526883;opacity:1;}
.maafast .brand-icon {border-radius:13px;background:#142839;}
.maafast .segment {padding:4px;border-radius:15px;background:#dfeafd;}
.maafast button {font-weight:700;font-size:14px;min-height:40px;padding:0 14px;
    border:none;border-radius:12px;box-shadow:none;background:#e0ebff;color:#2454c6;
    text-shadow:none;outline-offset:2px;}
.maafast button:focus-visible {outline:2px solid #154ac3;}
.maafast button:hover {background:#d0e1ff;}
.maafast button:active {background:#c3d8ff;}
.maafast button:disabled {color:#6c809e;background:#e1eafa;}
.maafast button.mode {min-height:36px;background:transparent;color:#526883;padding:0 16px;
    font-size:14px;border-radius:11px;}
.maafast button.mode:hover {color:#1447bc;}
.maafast button.mode:checked {background:#fff;color:#2254d5;box-shadow:0 2px 5px rgba(37,69,120,0.10);}
.maafast button.refresh {background:transparent;color:#2458df;padding:0 10px;min-height:38px;}
.maafast button.refresh:hover {background:#dce8fe;}
.maafast button.refresh:disabled {color:#62799b;}
.maafast .app-card {background:#fbfdff;border:1px solid #cddff8;
    border-radius:21px;padding:19px;box-shadow:0 4px 12px rgba(35,67,121,0.055);}
.maafast .app-name {font-size:18px;font-weight:900;color:#142642;}
.maafast .app-sub {font-size:12px;color:#526883;}
.maafast .mark {font-size:23px;font-weight:900;min-height:46px;min-width:46px;border-radius:14px;}
.maafast .mark.meow {color:#f8fbff;background:linear-gradient(135deg,#4389fa,#244dcc);}
.maafast .mark.end {color:#ffdf62;background:linear-gradient(135deg,#354a64,#182434);}
.maafast .pill {padding:4px 10px;background:#e5efff;color:#42628e;
    border-radius:10px;font-size:12px;font-weight:700;}
.maafast .ok {background:#d9f5ee;color:#08765e;}
.maafast .new {background:#dce8ff;color:#1c50ce;}
.maafast .warn {background:#fff0d8;color:#925513;}
.maafast .err {background:#ffe6e6;color:#ad303c;}
.maafast .version-box {background:#eff5ff;border-radius:13px;padding:12px 16px;}
.maafast .caption {font-size:12px;font-weight:500;color:#536c8e;}
.maafast .number {font-size:18px; font-weight:800; color:#18375f; font-feature-settings:"tnum";}
.maafast .number-accent {color:#2458df;}
.maafast .arrow {color:#7291bf;font-size:20px;}
.maafast .metadata {color:#465f81;font-size:13px;}
.maafast .symbol {color:#5077b6;}
.maafast button.primary {background:#2458df; color:white;min-height:46px; border-radius:13px;font-size:15px;}
.maafast button.primary:hover {background:#1a4bce;}
.maafast button.primary:active {background:#123cae;}
.maafast button.primary:disabled {background:#dce8fb;color:#627b9f;}
.maafast button.action {min-height:46px;font-size:14px; padding:0 12px; border-radius:13px;}
.maafast button.batch {min-height:48px;}
.maafast .notice {padding:15px 18px;background:#f9fbff;border:1px solid #d3e1f6;border-radius:16px;}
.maafast .notice-title {color:#243e62;font-size:14px;font-weight:800;}
.maafast .notice-text {font-size:13px; color:#526883;}
.maafast .error-text {font-size:13px;color:#a42d37;}
.maafast .feedback {color:#204ea8;font-size:13px;font-weight:600;}
.maafast progressbar trough {min-height:6px; border-radius:5px;background:#dbe8fc; border:0;}
.maafast progressbar progress {min-height:6px; border-radius:5px;background:#2458df;border:0;}
.maafast .small .app-card {padding:14px;border-radius:17px;}
.maafast .small .app-name {font-size:16px;}
.maafast .small .version-box {padding:9px 12px;}
.maafast .small .number {font-size:16px;}
.maafast .small button.mode {padding:0 11px; font-size:13px;}
.maafast .small .mark {min-width:40px;min-height:40px;font-size:21px;border-radius:12px;}
.maafast .small .pill {font-size:11px;padding:4px 8px;}
.maafast .small .notice {padding:13px;}
"""

def box(vertical=False, spacing=0, cls=None):
    b = Gtk.Box(orientation=Gtk.Orientation.VERTICAL if vertical else Gtk.Orientation.HORIZONTAL,
                spacing=spacing)
    if cls:
        b.add_css_class(cls)
    return b


def label(text, css, *, expand=False, wrap=False, align=0):
    t = Gtk.Label(label=text, xalign=align)
    t.add_css_class(css)
    t.set_hexpand(expand)
    if wrap:
        t.set_wrap(True)
        t.set_wrap_mode(Pango.WrapMode.WORD_CHAR)
        t.set_width_chars(1)
    else:
        t.set_ellipsize(Pango.EllipsizeMode.END)
    return t


def text_button(text, cls, callback):
    btn = Gtk.Button(label=text)
    btn.add_css_class(cls)
    btn.connect("clicked", callback)
    return btn


def icon(name, size=18):
    image = Gtk.Image.new_from_icon_name(name)
    image.set_pixel_size(size)
    image.add_css_class("symbol")
    return image


def brand_icon():
    try:
        if zipfile.is_zipfile(sys.argv[0]):
            with zipfile.ZipFile(sys.argv[0]) as app:
                data = app.read("maa-fast.png")
        else:
            data = (Path(__file__).resolve().parents[1] / "res/mipmap-xxhdpi/ic_launcher.png").read_bytes()
        texture = Gdk.Texture.new_from_bytes(GLib.Bytes.new(data))
        image = Gtk.Image.new_from_paintable(texture)
        image.set_pixel_size(48)
        return image
    except (AttributeError, OSError, KeyError, GLib.Error):
        return icon("folder-download-symbolic", 42)


def app_mark(k, package):
    theme = Gtk.IconTheme.get_for_display(Gdk.Display.get_default())
    if package and theme.has_icon(package):
        return icon(package, 46)
    first = k in ("maa", "meow")
    t = label("M" if first else "E", "mark", align=.5)
    t.add_css_class("meow" if first else "end")
    t.set_valign(Gtk.Align.CENTER)
    return t


class Card:
    def __init__(self, page, k):
        self.page, self.k = page, k
        self.local, self.remote, self.problem = None, None, ""
        self.checked = False
        self.operation = "check"
        self.root = box(True, 16, "app-card")
        self.root.set_hexpand(True)
        head = box(spacing=11)
        self.root.append(head)
        head.append(app_mark(k, page.api.ANDROID_PACKAGES.get(k)))
        titles = box(True, 2)
        titles.set_hexpand(True)
        self.title = label("MAA 明日方舟" if k == "meow" else page.api.PROJECTS[k][0],
                           "app-name", expand=True)
        titles.append(self.title)
        product = {"meow": "MaaMeow", "end-apk": "MaaEnd", "maa": "MAA CLI", "end": "MaaEnd"}[k]
        arch = {"aarch64": "ARM64", "x86_64": "x86_64"}.get(page.api.ARCH, page.api.ARCH)
        titles.append(label(product + "  ·  " + arch, "app-sub", expand=True))
        head.append(titles)
        self.pill = label("检查中", "pill", align=.5)
        self.pill.set_valign(Gtk.Align.CENTER)
        self.pill.set_ellipsize(Pango.EllipsizeMode.NONE)
        head.append(self.pill)
        versions = box(spacing=8, cls="version-box")
        self.root.append(versions)
        def version_column(title, align):
            column = box(True, 1)
            column.set_hexpand(True)
            column.append(label(title, "caption", align=align))
            value = label("—", "number", expand=True, align=align)
            column.append(value)
            versions.append(column)
            return value
        self.local_label = version_column("已安装", 0)
        versions.append(label("→", "arrow", align=.5))
        self.remote_label = version_column("最新版本", 1)
        self.remote_label.add_css_class("number-accent")
        meta = box(spacing=8)
        meta.append(icon("folder-download-symbolic", 16))
        self.meta = label("正在读取版本…", "metadata", expand=True, wrap=True)
        meta.append(self.meta)
        self.root.append(meta)
        self.detail = label("", "error-text", expand=True, wrap=True)
        self.detail.set_visible(False)
        self.root.append(self.detail)
        actions = box(spacing=10)
        actions.set_vexpand(True)
        actions.set_valign(Gtk.Align.END)
        self.resource = None
        if k in ("meow", "maa"):
            self.resource = text_button("更新资源", "action", lambda *_: page.start([(k, "resources")]))
            actions.append(self.resource)
        self.action = text_button("检查中…", "primary", self.perform)
        self.action.set_hexpand(True)
        actions.append(self.action)
        self.root.append(actions)
        self.show()

    def perform(self, *_):
        if self.operation == "check":
            self.page.check([self.k])
        else:
            self.page.start([(self.k, self.operation)])

    def badge(self, text, color):
        for c in ("ok", "new", "warn", "err"):
            self.pill.remove_css_class(c)
        self.pill.set_text(text)
        if color:
            self.pill.add_css_class(color)

    def needs_update(self):
        return bool(self.checked and self.local and self.remote and
                    not self.page.api.version_state(self.local, self.remote["tag"]))

    def show(self):
        android = self.k in self.page.api.ANDROID_PACKAGES
        a = self.local or ("未检测到" if android else "未安装")
        b = self.remote["tag"] if self.remote else "—"
        self.local_label.set_text(a if self.checked or self.local else "—")
        self.local_label.set_tooltip_text(a)
        self.remote_label.set_text(b)
        self.remote_label.set_tooltip_text(b)
        info = "资源可单独更新" if self.resource else "资源随本体更新"
        if self.k == "maa":
            stamp = self.page.api.state(self.k).get("resource")
            if stamp:
                info = "资源 " + str(stamp)[:10]
        if self.remote and self.remote.get("size"):
            info = f'{self.remote["size"]/1048576:.1f} MiB  ·  {info}'
        self.meta.set_text(info)
        self.detail.set_visible(bool(self.problem))
        self.detail.set_text(self.problem)
        if self.resource:
            self.resource.set_sensitive(bool(self.local) or android)
        if not self.checked:
            self.badge("检查中", None)
            self.operation, caption = "check", "检查中…"
        elif self.problem:
            self.badge("检查失败", "err")
            self.operation, caption = "check", "重新检查"
        elif not self.local:
            self.badge("未检测到" if android else "未安装", "warn")
            self.operation, caption = "install", "安装或更新" if android else "安装应用"
        elif self.needs_update():
            self.badge("可更新", "new")
            self.operation, caption = "install", "更新应用"
        else:
            self.badge("已是最新" if self.page.api.version_state(self.local, b) == "已是最新版"
                       else "本机较新", "ok")
            self.operation, caption = ("launch", "打开应用") if android else ("check", "检查版本")
        self.action.set_label(caption)
        self.action.set_sensitive(self.checked)


class Dashboard:
    def __init__(self, app, api):
        self.app, self.api = app, api
        self.busy, self.closed, self.generation = False, False, 0
        self.cards, self.layout = {}, None
        self.android = bool(api.shutil.which("droidloomctl"))
        self.win = Gtk.ApplicationWindow(application=app, title="MAA 秒更（Linux）")
        self.win.add_css_class("maafast")
        self.win.set_default_size(892, 614)
        self.win.connect("close-request", self.closing)
        self.win.connect("map", lambda *_: api.launch_event("mapped"))
        css = Gtk.CssProvider()
        css.load_from_data(CSS)
        Gtk.StyleContext.add_provider_for_display(Gdk.Display.get_default(), css,
                                                  Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        bar = Gtk.WindowHandle()
        self.head = box(spacing=12, cls="masthead")
        logo = box(cls="brand-icon")
        logo.set_overflow(Gtk.Overflow.HIDDEN)
        logo.set_valign(Gtk.Align.CENTER)
        logo.append(brand_icon())
        self.head.append(logo)
        captions = box(True)
        captions.set_hexpand(True)
        captions.append(label("MAA 秒更", "title-text", expand=True))
        self.subtitle = label("", "subtitle", expand=True)
        captions.append(self.subtitle)
        self.head.append(captions)
        self.controls = Gtk.WindowControls(side=Gtk.PackType.END)
        self.controls.set_decoration_layout(":minimize,maximize,close")
        self.head.append(self.controls)
        bar.set_child(self.head)
        self.win.set_titlebar(bar)
        self.outer = Gtk.ScrolledWindow()
        self.outer.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        self.win.set_child(self.outer)
        self.body = box(True, 17)
        self.body.set_margin_top(9)
        self.body.set_margin_bottom(23)
        self.outer.set_child(self.body)
        self.top = box(spacing=8)
        self.body.append(self.top)
        self.mode = box(spacing=3, cls="segment")
        self.mode.set_homogeneous(True)
        self.top.append(self.mode)
        self.tabs = {}
        for android, name in [(True, "安卓助手"), (False, "Linux 原生")]:
            btn = Gtk.ToggleButton(label=name)
            btn.add_css_class("mode")
            if self.tabs:
                btn.set_group(self.tabs[True])
            btn.set_active(android == self.android)
            btn.connect("toggled", self.switch, android)
            self.tabs[android] = btn
            self.mode.append(btn)
        gap = box()
        gap.set_hexpand(True)
        self.top.append(gap)
        self.refresh = text_button("检查更新", "refresh", lambda *_: self.check(list(self.cards)))
        refresh_row = box(spacing=7)
        refresh_row.append(icon("view-refresh-symbolic", 17))
        self.refresh_text = label("检查更新", "refresh-label")
        refresh_row.append(self.refresh_text)
        self.refresh.set_child(refresh_row)
        self.refresh.set_tooltip_text("重新检查两个应用的版本")
        self.refresh.set_valign(Gtk.Align.CENTER)
        self.top.append(self.refresh)
        self.rows = box(spacing=16)
        self.body.append(self.rows)
        self.batch = text_button("全部更新", "batch", self.update_all)
        self.batch.add_css_class("primary")
        self.body.append(self.batch)
        self.notice = box(spacing=11, cls="notice")
        self.body.append(self.notice)
        note_icon = icon("dialog-information-symbolic", 19)
        note_icon.set_valign(Gtk.Align.START)
        self.notice.append(note_icon)
        note = box(True, 5)
        note.set_hexpand(True)
        self.notice.append(note)
        self.note_title = label("", "notice-title", expand=True, wrap=True)
        self.hint = label("", "notice-text", expand=True, wrap=True)
        note.append(self.note_title)
        note.append(self.hint)
        self.status = label("", "feedback", expand=True, wrap=True)
        self.status.set_selectable(True)
        self.status.set_visible(False)
        note.append(self.status)
        self.progress = Gtk.ProgressBar()
        self.progress.set_visible(False)
        note.append(self.progress)
        self.outer.get_hadjustment().connect("changed", self.resize)
        self.win.connect("notify::default-width", self.resize)
        self.win.connect("map", self.resize)
        self.resize()
        self.select_mode(self.android)

    def resize(self, *_):
        width = (int(self.outer.get_hadjustment().get_page_size()) or self.win.get_width()
                 or self.win.get_default_size()[0] or 892)
        compact, stacked = width < 510, width < 760
        margin = max(22, (width-1080)//2) if not compact else 13
        metric = (compact, stacked, margin)
        if metric == self.layout:
            return
        self.layout = metric
        self.body.set_margin_start(margin)
        self.body.set_margin_end(margin)
        self.head.set_margin_start(max(0, margin - 22))
        self.subtitle.set_text("v" + self.api.VERSION + "  ·  Linux" +
                               ("" if compact else "  ·  多源加速"))
        self.body.set_spacing(13 if compact else 17)
        self.rows.set_spacing(13 if compact else 16)
        self.rows.set_orientation(Gtk.Orientation.VERTICAL if stacked else Gtk.Orientation.HORIZONTAL)
        self.rows.set_homogeneous(not stacked)
        self.controls.set_decoration_layout(":close" if compact else ":minimize,maximize,close")
        self.refresh_text.set_visible(width >= 412)
        if compact:
            self.body.add_css_class("small")
        else:
            self.body.remove_css_class("small")

    def switch(self, button, android):
        if button.get_active() and not self.busy and self.android != android:
            self.select_mode(android)

    def select_mode(self, android):
        self.android = android
        self.generation += 1
        while self.rows.get_first_child():
            self.rows.remove(self.rows.get_first_child())
        self.cards.clear()
        self.status.set_visible(False)
        self.note_title.set_text("安卓助手  ·  Droidloom" if android else "Linux 原生助手")
        self.hint.set_text(
            "直接覆盖安装，保留数据。单独更新 MaaMeow 资源时，需要 Linux 管理员授权。"
            if android and self.api.shutil.which("droidloomctl") else
            "未检测到 Droidloom。可切换到 Linux 原生，或在安装 Droidloom 后重试。"
            if android else "只管理秒更安装的本机副本。安装目录为 " + str(self.api.BASE))
        for k in (("meow", "end-apk") if android else self.api.NATIVE):
            card = self.cards[k] = Card(self, k)
            self.rows.append(card.root)
        self.check(list(self.cards))

    def closing(self, *_):
        if self.busy:
            # Keep the held application alive until the active install completes.
            self.win.set_visible(False)
            return True
        self.closed = True
        self.generation += 1
        return False

    def message(self, text, error=False):
        self.status.set_text(text)
        self.status.set_visible(bool(text))
        self.status.remove_css_class("feedback" if error else "error-text")
        self.status.add_css_class("error-text" if error else "feedback")
        if text and self.busy:
            self.batch.set_tooltip_text(text)

    def update_buttons(self):
        reading = any(not c.checked for c in self.cards.values())
        self.refresh.set_sensitive(not reading and not self.busy)
        n = sum(c.needs_update() for c in self.cards.values())
        self.batch.set_sensitive(not reading and not self.busy and n > 0)
        if self.busy:
            return
        if reading:
            self.batch.set_label("正在检查更新…")
        elif n:
            self.batch.set_label("全部更新" if n > 1 else "更新 1 个应用")
        elif any(c.problem for c in self.cards.values()):
            self.batch.set_label("检查未完成")
        elif all(c.local for c in self.cards.values()):
            self.batch.set_label("全部已是最新版本")
        else:
            self.batch.set_label("暂无可更新的应用")

    def check(self, keys):
        if self.busy or self.closed:
            return
        generation = self.generation
        self.message("")
        for k in keys:
            card = self.cards[k]
            card.checked, card.problem, card.remote = False, "", None
            card.show()
            threading.Thread(target=self.read_version, args=(generation, k), daemon=True).start()
        self.update_buttons()

    def read_version(self, generation, k):
        local, info, problem = None, None, ""
        try:
            local = self.api.installed_tag(k)
            GLib.idle_add(self.found, generation, k, local, None, "", False)
            info = self.api.latest(k, lambda *_: None)
        except Exception as exc:
            self.api.launch_event(k + " check failed " + type(exc).__name__)
            problem = "暂时无法获取最新版本，请检查网络后重试。"
        GLib.idle_add(self.found, generation, k, local, info, problem, True)

    def found(self, generation, k, local, info, problem, done):
        if self.closed or generation != self.generation or k not in self.cards:
            return False
        card = self.cards[k]
        card.local, card.remote, card.problem, card.checked = local, info, problem, done
        card.show()
        self.update_buttons()
        return False

    def update_all(self, *_):
        # A batch never installs absent apps or includes the other runtime.
        targets = [(k, "install") for k, c in self.cards.items() if c.needs_update()]
        if targets:
            self.start(targets)

    def start(self, actions):
        if self.busy or self.closed or not actions:
            return
        self.busy = True
        self.app.hold()
        self.mode.set_sensitive(False)
        self.rows.set_sensitive(False)
        self.batch.set_label("正在处理…")
        self.update_buttons()
        self.progress.set_visible(True)
        self.progress.pulse()
        self.message("正在准备…")
        for k, act in actions:
            self.cards[k].action.set_label({"launch":"正在打开…","resources":"更新资源中…",
                                           "install":"正在更新…"}[act])
        def report(text, fraction):
            if not self.closed and self.busy:
                self.message(text)
                if fraction is None:
                    self.progress.pulse()
                    self.batch.set_label("正在处理…")
                else:
                    self.progress.set_fraction(fraction)
                    self.batch.set_label(f"正在下载  {fraction:.0%}")
            return False
        def worker():
            results = []
            for k, act in actions:
                name = self.api.PROJECTS[k][0]
                try:
                    if act == "launch":
                        self.api.open_android(k)
                        result = "已打开应用"
                    else:
                        result = self.api.run(k, act, lambda msg, prefix=name: GLib.idle_add(
                            report, prefix + "  ·  " + str(msg)[:240], getattr(msg, "fraction", None)))
                    problem = False
                    self.api.launch_event(k + " " + act + " ok")
                except subprocess.TimeoutExpired:
                    result, problem = "系统响应超时，请确认目标环境已启动。", True
                except Exception as exc:
                    result, problem = str(exc)[:230] or "操作未完成，请重试。", True
                    self.api.launch_event(k + " " + act + " failed " + type(exc).__name__)
                local = None
                if act != "launch":
                    try:
                        local = self.api.installed_tag(k)
                    except Exception:
                        pass
                results.append((k, act, name + "  ·  " + result, local, problem))
            GLib.idle_add(self.finish, results)
        threading.Thread(target=worker, daemon=False).start()

    def finish(self, results):
        self.busy = False
        self.batch.set_tooltip_text(None)
        self.progress.set_visible(False)
        self.mode.set_sensitive(True)
        self.rows.set_sensitive(True)
        for k, act, text, local, error in results:
            if local:
                self.cards[k].local = local
            self.cards[k].show()
        self.message("\n".join(x[2] for x in results), any(x[4] for x in results))
        self.update_buttons()
        if not self.win.get_visible():
            self.closed = True
            self.generation += 1
            self.win.destroy()
        self.app.release()
        return False
