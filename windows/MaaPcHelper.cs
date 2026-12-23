using System;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Controls;
using System.Windows.Automation;
using System.Windows.Threading;
using Cursors = System.Windows.Input.Cursors;
using System.Collections.Generic;
using System.Diagnostics;
using System.Web.Script.Serialization;
using System.Threading.Tasks;
using System.Security.Cryptography;
using System.Text.RegularExpressions;

[assembly: System.Reflection.AssemblyVersion("2.5.0.0")]
partial class Helper : Window
{
    static string home = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MaaPcHelper");
    static string ver(string p)
    {
        if(isEnd(p)) return endVersion(p); return FileVersionInfo.GetVersionInfo(p + "\\MAA.exe").ProductVersion.Split('+')[0].TrimStart('v');
    }

    const string marker = @"\resource\version.json";
    static string date(string p)
    {
        return resourceStamp(File.ReadAllText(p + marker));
    }

    static IEnumerable<string> live()
    {
        foreach (var x in Process.GetProcessesByName("MAA").Concat(Process.GetProcessesByName("MaaEnd"))) { string p = null;
            try
            {
                p = Path.GetDirectoryName(exe(x));
            }
            catch
            {
            }
            finally
            {
                x.Dispose();
            }

            if (p != null && ((isEnd(p) && File.Exists(Path.Combine(p,"interface.json")) && !File.Exists(Path.Combine(p,"MAA.exe"))) || (!isEnd(p) && File.Exists(p + marker) && File.Exists(p + "\\MaaCore.dll"))))
                yield return p;
        }
    }

    [System.Runtime.InteropServices.DllImport("kernel32.dll", SetLastError = true)]
    static extern IntPtr OpenProcess(int access, bool inherit, int id);
    [System.Runtime.InteropServices.DllImport("kernel32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)]
    static extern bool QueryFullProcessImageName(IntPtr h, int flags, System.Text.StringBuilder path, ref int length);
    [System.Runtime.InteropServices.DllImport("kernel32.dll")]
    static extern bool CloseHandle(IntPtr h);
    static string exe(Process p)
    {
        var h = OpenProcess(4096, false, p.Id);
        if (h == IntPtr.Zero)
            return p.MainModule.FileName;
        try
        {
            int len = 2048;
            var path = new System.Text.StringBuilder(len);
            return QueryFullProcessImageName(h, 0, path, ref len) ? path.ToString() : p.MainModule.FileName;
        }
        finally
        {
            CloseHandle(h);
        }
    }

    TextBlock status, summary, cache;
    StackPanel list = new StackPanel();
    List<Button> actions = new List<Button>();
    List<Button> updateButtons = new List<Button>();
    bool busy;
    volatile bool cancel;
    volatile HttpWebRequest pending;
    Button stop, all;
    ProgressBar bar;
    DispatcherTimer watch = new DispatcherTimer
    {
        Interval = TimeSpan.FromSeconds(3)
    };
    static SolidColorBrush color(string c)
    {
        return new SolidColorBrush((Color)ColorConverter.ConvertFromString("#" + c));
    }

    static TextBlock txt(string s, double size, string fg = "172743", bool bold = false)
    {
        return new TextBlock
        {
            Text = s,
            FontSize = size,
            Foreground = color(fg),
            FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal,
            VerticalAlignment = VerticalAlignment.Center,
            TextTrimming = TextTrimming.CharacterEllipsis
        };
    }

    static StackPanel stack(bool horizontal = false)
    {
        return new StackPanel
        {
            Orientation = horizontal ? Orientation.Horizontal : Orientation.Vertical,
            VerticalAlignment = VerticalAlignment.Center
        };
    }

    static T add<T>(Panel p, T el, double x = 0, double y = 0)
        where T : FrameworkElement
    {
        el.Margin = new Thickness(x, y, 0, 0);
        p.Children.Add(el);
        return el;
    }

    static Grid grid(params double[] widths)
    {
        var g = new Grid();
        foreach (double w in widths)
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = w == 0 ? new GridLength(1, GridUnitType.Star) : new GridLength(w) });
        return g;
    }

    static T cell<T>(Grid g, int n, T el)
        where T : FrameworkElement
    {
        Grid.SetColumn(el, n);
        g.Children.Add(el);
        return el;
    }

    static Border panel(string bg, string stroke, double radius, UIElement child)
    {
        return new Border
        {
            Background = color(bg),
            BorderBrush = color(stroke),
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(radius),
            Child = child
        };
    }

    static FrameworkElement glyph(string path, string ink, double size = 18)
    {
        var a = new System.Windows.Shapes.Path
        {
            Data = Geometry.Parse(path),
            Stroke = color(ink),
            StrokeThickness = 1.8,
            StrokeLineJoin = PenLineJoin.Round,
            StrokeStartLineCap = PenLineCap.Round,
            StrokeEndLineCap = PenLineCap.Round
        };
        var c = new Canvas
        {
            Width = 24,
            Height = 24
        };
        c.Children.Add(a);
        return new Viewbox
        {
            Width = size,
            Height = size,
            Child = c,
            VerticalAlignment = VerticalAlignment.Center
        };
    }

    static ControlTemplate template(string s)
    {
        return (ControlTemplate)System.Windows.Markup.XamlReader.Parse("<ControlTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' xmlns:x='http://schemas.microsoft.com/winfx/2006/xaml' " + s + "</ControlTemplate>");
    }

    Button btn(int n, string name, string icon, string hint, int kind = 0)
    {
        string fg = kind == 1 ? "FFFFFF" : kind == 2 ? "35557C" : "1E3D69";
        var b = new Button
        {
            Height = kind == 2 ? 34 : 48,
            ToolTip = hint,
            Cursor = Cursors.Hand,
            Background = color(kind == 1 ? "2458DF" : kind == 2 ? "00FFFFFF" : "F5FFFFFF"),
            BorderBrush = color(kind == 1 ? "2250CC" : kind == 2 ? "00FFFFFF" : "CCD9EC")
        };
        b.Template = template(@"TargetType='Button'><Border Name='box' CornerRadius='10' BorderThickness='1' BorderBrush='{TemplateBinding BorderBrush}' Background='{TemplateBinding Background}'><ContentPresenter HorizontalAlignment='Center' VerticalAlignment='Center'/></Border><ControlTemplate.Triggers><Trigger Property='IsMouseOver' Value='True'><Setter TargetName='box' Property='Background' Value='#" + (kind == 1 ? "1645C4" : "E2EDFF") + @"'/></Trigger><Trigger Property='IsKeyboardFocused' Value='True'><Setter TargetName='box' Property='BorderBrush' Value='#203EBC'/></Trigger><Trigger Property='IsPressed' Value='True'><Setter TargetName='box' Property='Opacity' Value='.72'/></Trigger><Trigger Property='IsEnabled' Value='False'><Setter TargetName='box' Property='Opacity' Value='.55'/></Trigger></ControlTemplate.Triggers>");
        var sp = stack(true);
        if (icon != "")
            add(sp, glyph(icon, fg, kind == 2 ? 17 : 20));
        add(sp, txt(name, kind == 2 ? 13 : 15, fg, true), icon == "" ? 0 : 8);
        b.Content = sp;
        AutomationProperties.SetName(b, name);
        if (n >= 0)
        {
            actions.Add(b);
            if (n == 1 || n == 2 || n == 3 || n == 5 || n == 6) updateButtons.Add(b);
            b.Click += delegate
            {
                run(n);
            };
        }

        return b;
    }

    IEnumerable<CheckBox> rows()
    {
        return list.Children.OfType<CheckBox>();
    }

    void say(string s)
    {
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(new Action(() => say(s)));
            return;
        }

        status.Text = s;
        status.ToolTip = s;
        if (tray != null) tray.Text = s.Length > 60 ? s.Substring(0, 59) + "…" : s;
    }

    void cacheInfo()
    {
        cache.Text = "暂无离线包";
        try
        {
            using (var z = ZipFile.OpenRead(Path.Combine(home, "MaaResource-main.zip")))
            using (var r = new StreamReader(z.GetEntry("MaaResource-main/resource/version.json").Open()))
            {
                cache.Text = "离线资源包    " + Regex.Match(r.ReadToEnd(), @"\d{4}-\d\d-\d\d \d\d:\d\d").Value;
            }
        }
        catch
        {
        }
    }

    CheckBox row(Target t)
    {
        string p = t.Dir, dir = Path.GetFileName(p), name = t.Name;
        bool ld = dir.Contains("雷电"), mu = dir.ToLowerInvariant().Contains("mumu") || dir.Contains("木木");
        var result = resultFor(t);
        var c = new CheckBox
        {
            Tag = t,
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            Cursor = Cursors.Hand,
            Margin = new Thickness(0, 0, 0, 10),
            MinHeight = 84
        };
        string state = !t.Usable ? t.Problem : t.Running ? "运行中" : "未运行";
        AutomationProperties.SetName(c, name + " " + p + " " + state + (t.Saved ? " 已记住" : ""));
        if (!t.Usable) c.ToolTip = t.Problem + "。不会更新此目录。" + (t.Saved ? "可勾选后点「忘记路径」。" : "");
        c.Template = template(@"TargetType='CheckBox'><Border Name='box' CornerRadius='14' BorderThickness='1.5' BorderBrush='#DCE5F3' Background='#F2FFFFFF' Padding='16,10'><DockPanel><Border Name='tick' Width='20' Height='20' CornerRadius='6' BorderThickness='1.4' BorderBrush='#93A5BD' Margin='0,0,16,0'><Path Name='mark' Visibility='Hidden' Stroke='White' StrokeThickness='2' StrokeLineJoin='Round' Data='M0,5 L4,9 12,0' HorizontalAlignment='Center' VerticalAlignment='Center'/></Border><ContentPresenter/></DockPanel></Border><ControlTemplate.Triggers><Trigger Property='IsMouseOver' Value='True'><Setter TargetName='box' Property='BorderBrush' Value='#86ABFA'/></Trigger><Trigger Property='IsChecked' Value='True'><Setter TargetName='box' Property='BorderBrush' Value='#356FE8'/><Setter TargetName='box' Property='Background' Value='#EDF5FF'/><Setter TargetName='tick' Property='Background' Value='#2458DF'/><Setter TargetName='tick' Property='BorderBrush' Value='#2458DF'/><Setter TargetName='mark' Property='Visibility' Value='Visible'/></Trigger><Trigger Property='IsKeyboardFocused' Value='True'><Setter TargetName='tick' Property='BorderBrush' Value='#1837B0'/></Trigger></ControlTemplate.Triggers>");
        var g = grid(52, 0, 120, 166, 76);
        c.Content = g;
        var badge = cell(g, 0, panel(ld ? "FFF1CB" : "E1F0FF", "00FFFFFF", 12, glyph(ld ? "M14 2 L4 14 H11 L10 22 20 9 H13 Z" : mu ? "M3 19 V5 L12 15 21 5 V19" : "M3 5 H21 V17 H3 Z M8 21 H16 M12 17 V21", ld ? "AF6500" : "2264CE", 26)));
        badge.Height = 44;
        badge.Width = 44;
        badge.HorizontalAlignment = HorizontalAlignment.Left;
        var a = cell(g, 1, stack());
        var headline = add(a, new DockPanel { LastChildFill = true });
        var flags = stack(true);
        DockPanel.SetDock(flags, Dock.Right);
        add(headline, flags, 8);
        var badgeText = txt(state, 11.5, !t.Usable ? "9A4D09" : t.Running ? "066849" : "516784", true);
        var stateBadge = add(flags, panel(!t.Usable ? "FFF0D9" : t.Running ? "D9F5E9" : "E6EDF6", "00FFFFFF", 6, badgeText));
        stateBadge.Padding = new Thickness(6, 1, 6, 1);
        if (t.Saved)
            add(flags, glyph("M6 3 H18 V21 L12 17 6 21 Z M9 10 L11 12 15 8", "285BD5", 16), 5).ToolTip = "已记住路径";
        var title = add(headline, txt(name, 16, "142642", true));
        title.ToolTip = name;
        headline.HorizontalAlignment = HorizontalAlignment.Left;
        a.Margin = new Thickness(0, 0, 14, 0);
        add(a, txt(p, 12, "526883"), 0, 4).ToolTip = t.Exe;
        var v = cell(g, 2, stack());
        add(v, txt("本体版本", 12, "596E8A"));
        add(v, txt(t.Version == null ? "—" : "v" + t.Version, 14, "213958", true), 0, 3).ToolTip = t.Version;
        var d = cell(g, 3, stack());
        add(d, txt(t.End ? "更新渠道" : "资源时间", 12, "596E8A"));
        add(d, txt(t.Usable ? t.Resources : t.Saved ? "可勾选后忘记路径" : "已跳过", 14, "213958", true), 0, 3);
        if (result != null)
        {
            showCheck(v, result.Core);
            showCheck(d, result.Resource);
        }
        var launch = cell(g, 4, btn(-1, "启动", "M6 4 L19 12 6 20 Z",
            !t.Usable ? t.Problem : t.Running ? "该实例已在运行" : "启动 " + t.Exe, 2));
        launch.Background = color("F7FAFF");
        launch.BorderBrush = color("C2D6F7");
        launch.IsEnabled = t.Usable && !t.Running;
        ToolTipService.SetShowOnDisabled(launch, true);
        AutomationProperties.SetName(launch, "启动 " + name);
        launch.Click += delegate(object sender, RoutedEventArgs e)
        {
            e.Handled = true;
            if (busy || !launch.IsEnabled) return;
            try
            {
                ensureUnchanged(t);
                if (isRunning(t.Dir)) say(name + " 已在运行。");
                else
                {
                    using (var child = Process.Start(new ProcessStartInfo(t.Exe)
                        { WorkingDirectory = t.Dir, UseShellExecute = true }))
                        if (child == null) throw new IOException("程序未启动");
                    say("已启动 " + name + "。");
                }
                scan(true);
            }
            catch (Exception ex) { say("启动失败：" + ex.Message); }
        };
        c.Checked += delegate
        {
            count();
        };
        c.Unchecked += delegate
        {
            count();
        };
        return c;
    }

    Helper()
    {
        Title = "MAA 更新助手";
        Width = 862;
        Height = Math.Min(730, SystemParameters.WorkArea.Height - 14);
        MinWidth = 804;
        MinHeight = 490;
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        FontFamily = new FontFamily("Microsoft YaHei UI");
        UseLayoutRounding = true;
        var bg = new LinearGradientBrush(color("DFEDFF").Color, color("F0F5FD").Color, 67);
        bg.GradientStops.Add(new GradientStop(color("F4F8FF").Color, .48));
        Background = bg;
        var root = new Grid
        {
            Margin = new Thickness(26, 15, 26, 14)
        };
        Content = root;
        foreach (int h in new[]
        {
            68,
            52,
            0,
            52,
            65,
            42
        }

        )
            root.RowDefinitions.Add(new RowDefinition { Height = h == 0 ? new GridLength(1, GridUnitType.Star) : new GridLength(h) });
        var head = grid(65, 0, 238, 112);
        add(root, head);
        var art = BitmapFrame.Create(System.Reflection.Assembly.GetExecutingAssembly().GetManifestResourceStream("logo.png"), BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
        Icon = art;
        cell(head, 0, new Image { Source = art, Width = 54, Height = 54, HorizontalAlignment = HorizontalAlignment.Left });
        var titles = cell(head, 1, stack());
        add(titles, txt("MAA 更新助手", 23, "122748", true));
        add(titles, txt("v2.5   ·   Windows x64   ·   多源加速", 12, "526989"), 0, 2);
        cache = cell(head, 2, txt("", 12, "506682"));
        cache.HorizontalAlignment = HorizontalAlignment.Right;
        cache.Margin = new Thickness(0, 0, 8, 0);
        cell(head, 3, btn(4, "下载目录", "M2 7 V5 H9 L11 8 H22 V20 H2 Z M2 10 H22", "打开下载及缓存目录", 2));
        var tools = grid(92, 0, 108, 106, 95, 78);
        add(root, tools);
        Grid.SetRow(tools, 1);
        cell(tools, 0, txt("本机实例", 17, "182C4C", true));
        summary = cell(tools, 1, txt("", 13, "4D6282"));
        var livePanel = cell(tools, 2, stack(true));
        add(livePanel, new System.Windows.Shapes.Ellipse { Fill = color("139978"), Width = 8, Height = 8, VerticalAlignment = VerticalAlignment.Center });
        add(livePanel, txt("自动识别中", 13, "33625C"), 7);
        var choose = cell(tools, 3, btn(-1, "添加路径", "M12 4 V20 M4 12 H20", "选择或拖入 MAA、MaaEnd 程序或快捷方式，支持多选", 2));
        choose.Click += delegate { pickPrograms(); };
        actions.Add(choose);
        all = cell(tools, 4, btn(-1, "全选 / 清空", "", "全选可更新的实例，或取消所有选择", 2));
        all.Click += delegate
        {
            bool flag = rows().Any(c => ((Target)c.Tag).Usable && c.IsChecked != true);
            foreach (var c in rows()) c.IsChecked = flag && ((Target)c.Tag).Usable;
        };
        cell(tools, 5, btn(0, "刷新", "M20 9 A8.5 8.5 0 1 0 20 16 M20 3 V9 H14", "重新读取本地路径、版本和资源时间", 2));
        var sc = add(root, new ScrollViewer { Content = list, VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled });
        Grid.SetRow(sc, 2);
        var opt = grid(112, 6, 110, 0, 124);
        add(root, opt);
        Grid.SetRow(opt, 3);
        rememberButton = cell(opt, 0, btn(-1, "记住路径", "M6 3 H18 V21 L12 17 6 21 Z M9 10 L11 12 15 8", "追加保存勾选的安装位置，不影响其他记录", 2));
        rememberButton.Background = color("F5FFFFFF");
        rememberButton.BorderBrush = color("BBCFEF");
        rememberButton.Click += delegate { changeSaved(false, checkedTargets().Select(t => t.Exe).ToArray()); };
        forgetButton = cell(opt, 2, btn(-1, "忘记路径", "M6 3 H18 V21 L12 17 6 21 Z M9 10 H15", "仅忘记勾选的路径，不会删除程序或数据", 2));
        forgetButton.Click += delegate { changeSaved(true, checkedTargets().Select(t => t.Exe).ToArray()); };
        savedCount = cell(opt, 3, txt("", 13, "506682"));
        savedCount.Margin = new Thickness(12, 0, 0, 0);
        checkButton = cell(opt, 4, btn(7, "检查更新", "M17 10 A7 7 0 1 1 3 10 A7 7 0 1 1 17 10 M15 15 L21 21", "只检查勾选实例的本体版本和资源，不下载安装包", 2));
        checkButton.Background = color("F5FFFFFF");
        checkButton.BorderBrush = color("BBCFEF");
        var choices = grid(184, 10, 0, 10, 0, 10, 0, 10, 0);
        add(root, choices);
        Grid.SetRow(choices, 4);
        cell(choices, 0, btn(6, "一键更新本体和资源", "M20 9 A8.5 8.5 0 1 0 20 16 M20 3 V9 H14 M12 7 V16 M8 12 L12 16 16 12", "更新所选本体和资源，只重启已运行且有改动的实例", 1));
        cell(choices, 2, btn(1, "更新资源", "M12 3 V15 M6 9 L12 15 18 9 M3 15 V21 H21 V15", "获取官方资源，自动复用有效缓存"));
        cell(choices, 4, btn(2, "更新本体", "M3 5 H21 V19 H3 Z M3 9 H21 M12 17 V11 M9 14 L12 11 15 14", "检查并下载最新稳定版"));
        cell(choices, 6, btn(3, "本机同步", "M3 7 H21 L17 3 M21 17 H3 L7 21", "从未勾选、同版本的已记住或正在运行的 MAA 同步较新资源"));
        cell(choices, 8, btn(5, "离线装资源", "M3 7 L12 2 21 7 V17 L12 22 3 17 Z M3 7 L12 12 21 7 M12 12 V22", "安装已缓存的资源包，全程无需联网"));
        var foot = grid(25, 0, 96);
        add(root, foot);
        Grid.SetRow(foot, 5);
        cell(foot, 0, glyph("M12 2 A10 10 0 1 1 11.99 2 M12 11 V17 M12 7 V7.5", "526C91", 16));
        status = cell(foot, 1, txt("", 13, "465E80"));
        stop = cell(foot, 2, btn(-1, "取消", "", "取消本次检查或下载", 2));
        stop.Visibility = Visibility.Collapsed;
        stop.Click += delegate
        {
            cancel = true;
            var req = pending;
            if (req != null)
                req.Abort();
            say("正在取消…");
        };
        bar = add(root, new ProgressBar { Height = 3, IsIndeterminate = true, Visibility = Visibility.Collapsed, VerticalAlignment = VerticalAlignment.Bottom });
        Grid.SetRow(bar, 5);
        Closing += delegate (object sender, System.ComponentModel.CancelEventArgs e)
        {
            if (busy)
            {
                e.Cancel = true;
                say("任务进行中，请等候完成。");
            }
        };
        watch.Tick += delegate
        {
            if (!busy)
                try
                {
                    scan(true);
                }
                catch (IOException)
                {
                }
                catch (UnauthorizedAccessException)
                {
                }
        };
        Closed += delegate
        {
            watch.Stop();
        };
        enablePathDrop();
        scan();
        watch.Start();
    }

    class Asset
    {
        public string digest;
        public string name { get; set; }
        public string browser_download_url { get; set; }
        public long size { get; set; }
    }

    static IWebProxy configuredProxy(string url)
    {
        try
        {
            var uri = new Uri(url);
            var proxy = WebRequest.GetSystemWebProxy();
            if (proxy != null && !proxy.IsBypassed(uri) && proxy.GetProxy(uri) != uri) return proxy;
        }
        catch (Exception) { }
        return null;
    }

    static HttpWebResponse get(string url, Helper owner = null)
    {
        var proxy = configuredProxy(url);
        if (proxy != null)
            try { return officialRequest(url, owner, proxy); }
            catch (WebException ex)
            {
                if (ex.Response != null) ex.Response.Dispose();
                if (owner != null && owner.cancel) throw new OperationCanceledException();
            }
        return officialRequest(url, owner, null);
    }

    static HttpWebResponse officialRequest(string url, Helper owner, IWebProxy proxy)
    {
        var r = (HttpWebRequest)WebRequest.Create(url);
        r.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;
        r.Proxy = proxy;
        r.UserAgent = "MaaPcHelper/2.5";
        r.Timeout = proxy == null ? 18000 : 5500;
        r.ReadWriteTimeout = 30000;
        if (owner != null)
        {
            owner.pending = r;
            if (owner.cancel)
                throw new OperationCanceledException();
        }

        var a = (HttpWebResponse)r.GetResponse();
        if (a.ResponseUri.Scheme != "https")
            throw new Exception("下载连接不安全");
        return a;
    }

    static Asset latest(out Version version)
    {
        Exception error = null;
        foreach (string host in new[]
        {
            "api.github.com",
            "api.maa.plus",
            "api2.maa.plus"
        }

        )
            try
            {
                bool gh = host == "api.github.com";
                using (var a = get("https://" + host + (gh ? "/repos/MaaAssistantArknights/MaaAssistantArknights/releases/latest" : "/MaaAssistantArknights/api/version/stable.json")))
                using (var s = new StreamReader(a.GetResponseStream()))
                {
                    dynamic d = new JavaScriptSerializer().DeserializeObject(s.ReadToEnd());
                    string tag = gh ? d["tag_name"] : d["version"];
                    version = new Version(tag.TrimStart('v'));
                    object[] assets = gh ? d["assets"] : d["details"]["assets"];
                    foreach (dynamic f in assets)
                        if (f["name"] == "MAA-" + tag + "-win-x64.zip")
                        {
                            string url = f["browser_download_url"];
                            if (url.StartsWith("https://github.com/MaaAssistantArknights/", StringComparison.Ordinal))
                                return new Asset
                                {
                                    digest = gh && ((IDictionary<string, object>)f).ContainsKey("digest") && Regex.IsMatch((string)f["digest"] ?? "", "^sha256:[0-9a-f]{64}$") ? ((string)f["digest"]).Substring(7) : null,
                                    name = f["name"],
                                    size = (long)f["size"],
                                    browser_download_url = url
                                };
                        }

                    throw new Exception("找不到稳定版安装包");
                }
            }
            catch (Exception ex)
            {
                error = ex;
            }

        throw error;
    }

    // Only public release archives go to mirrors. Metadata stays on official HTTPS endpoints.
    static readonly string[] mirrors =
    {
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "https://gh.chjina.com/",
        "https://gh.monlor.com/"
    };
    const string resourceUrl = "https://github.com/MaaAssistantArknights/MaaResource/archive/refs/heads/main.zip";
    static string hex(byte[] b)
    {
        return BitConverter.ToString(b).Replace("-", "").ToLowerInvariant();
    }

    static string hashFile(string path)
    {
        using (var h = SHA256.Create())
        using (var f = File.OpenRead(path))
            return hex(h.ComputeHash(f));
    }

    static byte[] gitHash(string type, byte[] data)
    {
        byte[] prefix = System.Text.Encoding.ASCII.GetBytes(type + " " + data.Length + "\0");
        using (var h = SHA1.Create())
        {
            h.TransformBlock(prefix, 0, prefix.Length, prefix, 0);
            h.TransformFinalBlock(data, 0, data.Length);
            return h.Hash;
        }
    }

    sealed class GitFolder
    {
        public SortedDictionary<string, object> entries = new SortedDictionary<string, object>(StringComparer.Ordinal);
        public byte[] digest()
        {
            using (var s = new MemoryStream())
            {
                foreach (var pair in entries)
                {
                    var child = pair.Value as GitFolder;
                    byte[] key = System.Text.Encoding.UTF8.GetBytes((child == null ? "100644 " : "40000 ") + pair.Key.TrimEnd('/') + "\0");
                    s.Write(key, 0, key.Length);
                    var blob = child == null ? (byte[])pair.Value : child.digest();
                    s.Write(blob, 0, blob.Length);
                }

                return gitHash("tree", s.ToArray());
            }
        }
    }

    static string gitTree(string archive)
    {
        GitFolder root = new GitFolder();
        long sum = 0;
        using (var zip = ZipFile.OpenRead(archive))
        {
            if (zip.Entries.Count < 1000 || zip.Entries.Count > 50000)
                throw new InvalidDataException();
            foreach (var e in zip.Entries)
            {
                if (e.Name == "")
                    continue;
                if (!e.FullName.StartsWith("MaaResource-main/", StringComparison.Ordinal) || e.FullName.Contains("\\") || e.Length > 67108864 || (sum += e.Length) > 536870912)
                    throw new InvalidDataException();
                var path = e.FullName.Substring(17).Split('/');
                var node = root;
                if (path.Length > 32 || path.Any(n => n == "" || n == ".." || n == "." || n.Contains(":")))
                    throw new InvalidDataException();
                for (int i = 0; i < path.Length - 1; i++)
                {
                    string key = path[i] + "/";
                    if (!node.entries.ContainsKey(key))
                        node.entries.Add(key, new GitFolder());
                    node = (GitFolder)node.entries[key];
                }

                using (var data = e.Open())
                using (var buf = new MemoryStream())
                {
                    byte[] block = new byte[8192];
                    int n;
                    while ((n = data.Read(block, 0, block.Length)) > 0)
                    {
                        if (buf.Length + n > e.Length)
                            throw new InvalidDataException();
                        buf.Write(block, 0, n);
                    }

                    node.entries.Add(path.Last(), gitHash("blob", buf.ToArray()));
                }
            }
        }

        return hex(root.digest());
    }

    static string officialTree()
    {
        using (var a = get("https://api.github.com/repos/MaaAssistantArknights/MaaResource/commits/main"))
        using (var r = new StreamReader(a.GetResponseStream()))
        {
            dynamic meta = new JavaScriptSerializer().DeserializeObject(r.ReadToEnd());
            string root = meta["commit"]["tree"]["sha"];
            if (!Regex.IsMatch(root, "^[a-f0-9]{40}$"))
                throw new InvalidDataException();
            return root;
        }
    }

    void info(string s)
    {
        if (bench)
            Console.WriteLine(s);
        else
            say(s);
    }

    bool bench;
    static HttpWebRequest fastRequest(Route route)
    {
        var req = (HttpWebRequest)WebRequest.Create(route.Url);
        req.Proxy = route.Proxy;
        req.UserAgent = "MaaPcHelper/2.5";
        req.Timeout = 8500;
        req.ReadWriteTimeout = 9000;
        req.ServicePoint.ConnectionLimit = 16;
        return req;
    }

    static void publish(string temp, string dest)
    {
        if (File.Exists(dest))
            File.Replace(temp, dest, null);
        else
            File.Move(temp, dest);
    }

    sealed class Route
    {
        public string Url, Label;
        public IWebProxy Proxy;
        public double Speed;
        public long Size;
    }

    static Route[] orderedRoutes(IEnumerable<Route> routes)
    {
        return routes.Where(r => r.Speed > 0).OrderByDescending(r => r.Speed)
            .ThenByDescending(r => r.Proxy != null).ToArray();
    }

    Route[] measure(string original, long size, bool resourcePack, bool allowMirrors = true)
    {
        var routes = new List<Route>();
        var proxy = configuredProxy(original);
        if (proxy != null) routes.Add(new Route { Url = original, Proxy = proxy, Label = "系统代理" });
        routes.Add(new Route { Url = original, Label = "官方直连" });
        if (allowMirrors)
        {
            var sources = resourcePack ? mirrors.Concat(new[] { "https://fastgit.cc/", "https://ghproxy.monkeyray.net/" }) : mirrors;
            foreach (var prefix in sources)
                routes.Add(new Route { Url = prefix + (resourcePack ? resourceUrl : original), Label = new Uri(prefix).Host });
        }
        info("正在同时测速 " + routes.Count + " 条下载线路…");
        var requests = routes.Select(fastRequest).ToArray();
        var tasks = routes.Select((r, i) => Task.Run(() =>
        {
            var req = requests[i];
            int limit = size > 0 ? (int)Math.Min(524288, size) : 524288;
            req.AddRange(0, limit - 1);
            req.Timeout = req.ReadWriteTimeout = 4200;
            var sw = Stopwatch.StartNew();
            try
            {
                using (var res = (HttpWebResponse)req.GetResponse())
                using (var input = res.GetResponseStream())
                {
                    if (res.ResponseUri.Scheme != "https") return;
                    if (res.StatusCode == HttpStatusCode.PartialContent)
                    {
                        string header = res.Headers["Content-Range"] ?? "";
                        long total;
                        if (!long.TryParse(header.Split('/').Last(), out total) || total <= 0 ||
                            (size > 0 && size != total) || (resourcePack && total > 134217728)) return;
                        limit = (int)Math.Min(limit, total);
                        if (header != "bytes 0-" + (limit - 1) + "/" + total) return;
                        r.Size = total;
                    }
                    else if (res.StatusCode != HttpStatusCode.OK ||
                        (size > 0 && res.ContentLength > 0 && res.ContentLength != size)) return;
                    var data = new byte[limit];
                    int n = 0;
                    while (!cancel && n < limit && sw.ElapsedMilliseconds < 3900)
                    {
                        int read = input.Read(data, n, limit - n);
                        if (read == 0) break;
                        n += read;
                        if (n >= 65536 && sw.ElapsedMilliseconds >= 1600) break;
                    }
                    if (n >= Math.Min(limit, 32768) && n >= 4 && data[0] == 80 && data[1] == 75 &&
                        data[2] == 3 && data[3] == 4) r.Speed = n / Math.Max(0.001, sw.Elapsed.TotalSeconds);
                }
            }
            catch (WebException ex) { if (ex.Response != null) ex.Response.Dispose(); }
            catch (IOException) { }
            catch (ObjectDisposedException) { }
        })).ToArray();
        var clock = Stopwatch.StartNew();
        while (!Task.WaitAll(tasks, 50))
            if (cancel || clock.ElapsedMilliseconds >= 4500)
            {
                foreach (var request in requests) request.Abort();
                Task.WaitAll(tasks);
                break;
            }
        if (cancel) throw new OperationCanceledException();
        var ranked = orderedRoutes(routes);
        if (ranked.Length == 0) throw new IOException("没有可用的测速结果");
        string message = "测速选用 " + ranked[0].Label + "  ·  " +
            String.Join("，", ranked.Select(r => r.Label + " " + (r.Speed / 1e6).ToString("F2") + " MB/s"));
        info(message);
        if (!bench) log(message);
        return ranked;
    }

    void whole(Route route, string tmp, long size)
    {
        var req = fastRequest(route);
        pending = req;
        if (cancel) throw new OperationCanceledException();
        using (var res = (HttpWebResponse)req.GetResponse())
        using (var input = res.GetResponseStream())
        using (var output = File.Create(tmp))
        {
            if (res.StatusCode != HttpStatusCode.OK || res.ResponseUri.Scheme != "https")
                throw new InvalidDataException();
            long cap = size > 0 ? size : 134217728;
            var b = new byte[65536];
            var t = Stopwatch.StartNew();
            int n;
            while ((n = input.Read(b, 0, b.Length)) > 0)
            {
                if (cancel) throw new OperationCanceledException();
                if (output.Length + n > cap) throw new InvalidDataException();
                output.Write(b, 0, n);
                if (t.ElapsedMilliseconds > 600)
                {
                    info(String.Format("{0}  已下载 {1:F1} MB", route.Label, output.Length / 1e6));
                    t.Restart();
                }
            }
            if (size > 0 && output.Length != size) throw new EndOfStreamException();
        }
    }

    string fastResource(string file, string original)
    {
        var time = Stopwatch.StartNew();
        info("正在核对官方资源目录…");
        string tree = officialTree();
        if (File.Exists(file))
            try { if (gitTree(file) == tree) return file; } catch { }
        return rankedDownload(file, measure(original, 0, true), 0, f => gitTree(f) == tree, time);
    }

    string rankedDownload(string file, Route[] routes, long size, Func<string, bool> verify, Stopwatch watch)
    {
        string tmp = file + ".part";
        foreach (var route in routes)
        {
            if (cancel) throw new OperationCanceledException();
            try
            {
                info("正在下载  ·  " + route.Label + "  " + (route.Speed / 1e6).ToString("F2") + " MB/s");
                if (route.Size > 0) blocks(tmp, route, routes, watch);
                else whole(route, tmp, size);
                if (cancel) throw new OperationCanceledException();
                if (!verify(tmp)) throw new InvalidDataException("文件校验失败");
                if (cancel) throw new OperationCanceledException();
                publish(tmp, file);
                report(file, watch, route.Label + " 校验通过");
                return file;
            }
            catch (Exception ex)
            {
                if (cancel) throw new OperationCanceledException();
                if (!bench) log(route.Label + " 下载失败，切换线路：" + ex.Message);
            }
            finally { if (File.Exists(tmp)) File.Delete(tmp); }
        }
        throw new IOException("测速线路均下载失败");
    }


    void report(string file, Stopwatch t, string label)
    {
        var len = new FileInfo(file).Length;
        string result = String.Format("{0} {1} bytes {2:F2}s {3:F3} MB/s {4}", Path.GetFileName(file), len, t.Elapsed.TotalSeconds, len / 1000000.0 / t.Elapsed.TotalSeconds, label);
        if (bench)
            Console.WriteLine(result);
        else
            log(result);
    }

    byte[] range(Route route, long start, long end, long total, Func<bool> stopped)
    {
        var req = fastRequest(route);
        req.AddRange(start, end);
        var watch = Stopwatch.StartNew();
        using (var res = (HttpWebResponse)req.GetResponse())
        {
            if (res.ResponseUri.Scheme != "https" || res.StatusCode != HttpStatusCode.PartialContent || res.Headers["Content-Range"] != "bytes " + start + "-" + end + "/" + total)
                throw new InvalidDataException("Range");
            using (var stream = res.GetResponseStream())
            {
                var buf = new byte[(int)(end - start + 1)];
                int pos = 0;
                while (pos < buf.Length)
                {
                    if (cancel || stopped())
                        throw new OperationCanceledException();
                    if (watch.Elapsed.TotalSeconds > 28)
                        throw new TimeoutException();
                    int n = stream.Read(buf, pos, buf.Length - pos);
                    if (n == 0)
                        throw new EndOfStreamException();
                    pos += n;
                }

                return buf;
            }
        }
    }

    string fastCore(string file, Asset a)
    {
        var watch = Stopwatch.StartNew();
        if (File.Exists(file) && new FileInfo(file).Length == a.size && hashFile(file) == a.digest)
            return file;
        return rankedDownload(file, measure(a.browser_download_url, a.size, false), a.size,
            f => hashFile(f) == a.digest, watch);
    }

    void blocks(string tmp, Route route, Route[] routes, Stopwatch watch)
    {
        var candidates = routes.SkipWhile(r => r != route).Where(r => r.Size == route.Size).ToArray();
        int preferred = 0;
        long done = 0;
        int unit = route.Size <= 33554432 ? 650000 : 2097152;
        var refresh = Stopwatch.StartNew();
        using (var output = File.Create(tmp))
        {
            output.SetLength(route.Size);
            Parallel.For(0, (int)((route.Size + unit - 1) / unit),
                new ParallelOptions { MaxDegreeOfParallelism = 12 }, (idx, state) =>
            {
                if (cancel || state.ShouldExitCurrentIteration) return;
                long start = (long)idx * unit;
                long end = Math.Min(route.Size - 1, start + unit - 1);
                byte[] part = null;
                int first = System.Threading.Volatile.Read(ref preferred);
                for (int attempt = 0; attempt < Math.Max(2, candidates.Length); attempt++)
                {
                    if (cancel || state.ShouldExitCurrentIteration) return;
                    int position = (first + attempt) % candidates.Length;
                    try
                    {
                        part = range(candidates[position], start, end, route.Size, () => state.ShouldExitCurrentIteration);
                        if (attempt > 0 && position > first &&
                            System.Threading.Interlocked.CompareExchange(ref preferred, position, first) == first)
                        {
                            string msg = "分块切换至 " + candidates[position].Label + "，保留已下载部分";
                            info(msg);
                            if (!bench) log(msg);
                        }
                        break;
                    }
                    catch (WebException ex) { if (ex.Response != null) ex.Response.Dispose(); }
                    catch (IOException) { }
                    catch (InvalidDataException) { }
                    catch (TimeoutException) { }
                }
                if (part == null) throw new IOException("所有可用线路均未取得分块 " + idx);
                lock (output)
                {
                    output.Position = start;
                    output.Write(part, 0, part.Length);
                    done += part.Length;
                    if (refresh.ElapsedMilliseconds >= 600)
                    {
                        refresh.Restart();
                        info(String.Format("{0}  {1:F1} / {2:F1} MB    {3:F2} MB/s",
                            candidates[System.Threading.Volatile.Read(ref preferred)].Label,
                            done / 1e6, route.Size / 1e6, done / 1e6 / watch.Elapsed.TotalSeconds));
                    }
                }
            });
            if (cancel) throw new OperationCanceledException();
            if (done != route.Size) throw new EndOfStreamException();
        }
    }

    string download(string url, string name, long expected, Asset a = null)
    {
        string file = Path.Combine(home, name);
        try
        {
            if (a == null)
                return fastResource(file, url);
            if (a.digest != null)
                return fastCore(file, a);
            // Without a published digest, compare only the two official HTTPS paths.
            if (expected > 0 && (!File.Exists(file) || new FileInfo(file).Length != expected))
            {
                var timer = Stopwatch.StartNew();
                return rankedDownload(file, measure(url, expected, false, false), expected, f =>
                {
                    using (var archive = ZipFile.OpenRead(f))
                        return new FileInfo(f).Length == expected && archive.Entries.Count >= 10;
                }, timer);
            }
        }
        catch (Exception ex)
        {
            if (cancel || bench)
                throw;
            log("加速线路不可用：" + ex.Message);
        }

        if (bench)
            throw new Exception("无官方校验值");
        say("正在回退到官方源…");
        return direct(url, name, expected, a);
    }

    void benchmark(string folder)
    {
        bench = true;
        var v = new Version();
        var asset = latest(out v);
        Console.WriteLine("Version " + v);
        fastResource(Path.Combine(folder, "resource-" + Guid.NewGuid() + ".zip"), "https://codeload.github.com/MaaAssistantArknights/MaaResource/zip/refs/heads/main");
        if (asset.digest == null)
            throw new Exception("无本体哈希");
        fastCore(Path.Combine(folder, "core-" + Guid.NewGuid() + ".zip"), asset);
        Console.WriteLine("BENCH OK");
    }

    string direct(string url, string name, long expected, Asset asset)
    {
        string file = Path.Combine(home, name);
        if (expected == 0 && File.Exists(file) && File.GetLastWriteTimeUtc(file) <= DateTime.UtcNow.AddMinutes(-30))
        {
            try
            {
                say("检查官方资源时间，尝试复用本机缓存…");
                using (var resp = get("https://raw.githubusercontent.com/MaaAssistantArknights/MaaResource/main/resource/version.json", this))
                using (var reader = new StreamReader(resp.GetResponseStream()))
                using (var archive = ZipFile.OpenRead(file))
                using (var local = new StreamReader(archive.GetEntry("MaaResource-main/resource/version.json").Open()))
                {
                    if (reader.ReadToEnd() == local.ReadToEnd())
                        return file;
                }
            }
            catch
            {
                if (cancel)
                    throw;
            }
        }

        if (File.Exists(file) && (expected > 0 ? new FileInfo(file).Length == expected && (asset.digest == null || hashFile(file) == asset.digest) : File.GetLastWriteTimeUtc(file) > DateTime.UtcNow.AddMinutes(-30)))
            return file;
        say("连接官方源，正在获取 " + name);
        using (var a = get(url, this))
        using (var s = a.GetResponseStream())
        using (var w = File.Create(file + ".part"))
        {
            byte[] buf = new byte[65536];
            int n;
            var t = Stopwatch.StartNew();
            long prev = 0;
            while ((n = s.Read(buf, 0, buf.Length)) > 0)
            {
                if (cancel)
                    throw new OperationCanceledException();
                w.Write(buf, 0, n);
                if (t.ElapsedMilliseconds > 700)
                {
                    say(String.Format("正在下载 {0}    {1:F1} MB    {2:F0} KB/s", name, w.Length / 1048576.0, (w.Length - prev) / 1024.0 / t.Elapsed.TotalSeconds));
                    prev = w.Length;
                    t.Restart();
                }
            }

            if ((expected > 0 && w.Length != expected) || (a.ContentLength > 0 && w.Length != a.ContentLength))
                throw new Exception("下载不完整");
        }

        using (var z = ZipFile.OpenRead(file + ".part"))
            if (z.Entries.Count < 10)
                throw new Exception("压缩包异常");
        if (asset != null && asset.digest != null && hashFile(file + ".part") != asset.digest)
            throw new InvalidDataException("本体校验失败");
        publish(file + ".part", file);
        return file;
    }

    static bool resource(string rel)
    {
        return Regex.IsMatch(rel, @"^(resource|cache\\resource)\\.+\.(png|json)$", RegexOptions.IgnoreCase);
    }

    static string safe(string root, string rel)
    {
        if (Path.IsPathRooted(rel) || rel.Contains(":") || rel.Split('\\').Any(x => x.Length == 0 || x.EndsWith(".") || x.EndsWith(" ")))
            throw new Exception("包内路径无效");
        var f = Path.GetFullPath(Path.Combine(root, rel));
        if (!f.StartsWith(root + "\\", StringComparison.OrdinalIgnoreCase))
            throw new Exception("包内路径越界");
        return f;
    }

    static void unpack(string zip, string stage, bool res, bool overlay = false)
    {
        using (var z = ZipFile.OpenRead(zip))
        {
            foreach (var e in z.Entries)
            {
                if (e.Name == "")
                    continue;
                string r = e.FullName.Replace('/', '\\');
                if (res)
                {
                    if (!r.StartsWith("MaaResource-main\\"))
                        continue;
                    r = r.Substring(17);
                    if (!resource(r))
                        continue;
                }
                else if (Regex.IsMatch(r, @"^(config|data|debug|logs|cache)(\\|$)", RegexOptions.IgnoreCase))
                    continue;
                string dest = safe(stage, r);
                Directory.CreateDirectory(Path.GetDirectoryName(dest));
                e.ExtractToFile(dest, overlay);
            }
        }

        if (!File.Exists(stage + marker) || (!res && (!File.Exists(stage + "\\MAA.exe") || !File.Exists(stage + "\\MaaCore.dll"))))
            throw new Exception("包内缺少必要文件，请重新下载");
    }

    static void sync(string source, string stage)
    {
        var time = File.GetLastWriteTimeUtc(source + marker);
        int count = 0;
        foreach (string dir in new[]
        {
            @"\resource",
            @"\cache\resource"
        }

        )
        {
            if (!Directory.Exists(source + dir))
                continue;
            var dirs = new Stack<string>();
            dirs.Push(source + dir);
            while (dirs.Count > 0)
            {
                var folder = dirs.Pop();
                if ((File.GetAttributes(folder) & FileAttributes.ReparsePoint) != 0)
                    continue;
                foreach (var d in Directory.GetDirectories(folder))
                    dirs.Push(d);
                foreach (var f in Directory.GetFiles(folder))
                {
                    string r = f.Substring(source.Length + 1);
                    if (!resource(r) || File.GetLastWriteTimeUtc(f) != time || (File.GetAttributes(f) & FileAttributes.ReparsePoint) != 0)
                        continue;
                    string dest = safe(stage, r);
                    Directory.CreateDirectory(Path.GetDirectoryName(dest));
                    File.Copy(f, dest);
                    count++;
                }
            }
        }

        if (count < 1000 || !File.Exists(stage + marker) || !File.Exists(stage + @"\resource\global\YoStarJP\resource\version.json"))
            throw new Exception("无法识别完整的同批资源，请使用「更新资源」。");
    }

    static bool same(string a, string b)
    {
        if (!File.Exists(b) || new FileInfo(a).Length != new FileInfo(b).Length)
            return false;
        using (var h = SHA256.Create())
        using (var x = File.OpenRead(a))
        using (var y = File.OpenRead(b))
            return h.ComputeHash(x).SequenceEqual(h.ComputeHash(y));
    }

    static void guard(string path)
    {
        for (string x = path; x != null; x = Path.GetDirectoryName(x))
            if ((Directory.Exists(x) || File.Exists(x)) && (File.GetAttributes(x) & FileAttributes.ReparsePoint) != 0)
                throw new Exception("目标含链接，已停止：" + x);
    }

    static int install(string stage, string p, bool res)
    {
        if (isRunning(p))
            throw new Exception("目标还在运行，请完全退出后重试。");
        string backup = p + ".backup-" + DateTime.Now.ToString("yyyyMMdd-HHmmssfff");
        var changed = new List<string>();
        var existed = new HashSet<string>();
        bool keep = isEnd(p) || res || String.CompareOrdinal(date(p), date(stage)) <= 0;
        try
        {
            foreach (string f in Directory.GetFiles(stage, "*", SearchOption.AllDirectories).OrderBy(x => x.EndsWith(marker) ? 1 : 0))
            {
                string r = f.Substring(stage.Length + 1);
                if (!keep && resource(r) && File.Exists(p + "\\" + r) && File.GetLastWriteTimeUtc(p + "\\" + r) == File.GetLastWriteTimeUtc(p + marker))
                    continue;
                string target = safe(p, r);
                guard(target);
                if (same(f, target))
                    continue;
                if (File.Exists(target))
                {
                    string b = safe(backup, r);
                    Directory.CreateDirectory(Path.GetDirectoryName(b));
                    File.Copy(target, b);
                    existed.Add(r);
                }

                Directory.CreateDirectory(Path.GetDirectoryName(target));
                changed.Add(r);
                File.Copy(f, target, true);
            }
        }
        catch (Exception ex)
        {
            bool ok = true;
            changed.Reverse();
            foreach (var r in changed)
                try
                {
                    if (existed.Contains(r))
                        File.Copy(backup + "\\" + r, p + "\\" + r, true);
                    else
                        File.Delete(p + "\\" + r);
                }
                catch
                {
                    ok = false;
                }

            throw new Exception(ex.Message + (ok ? "\n已回退本次修改。" : "\n请检查备份：" + backup));
        }

        return changed.Count;
    }

    static void log(string message)
    {
        try
        {
            File.AppendAllText(Path.Combine(home, "更新记录.log"), DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + message + Environment.NewLine);
        }
        catch
        {
        }
    }

    static Process[] targets(string p)
    {
        var result = new List<Process>();
        foreach (var x in Process.GetProcessesByName(isEnd(p)?"MaaEnd":"MAA"))
        {
            try
            {
                if (String.Equals(exe(x), binary(p), StringComparison.OrdinalIgnoreCase))
                {
                    result.Add(x);
                    continue;
                }
            }
            catch
            {
                if (!x.HasExited)
                    throw new Exception("无法读取 MAA 路径，本次跳过");
            }

            x.Dispose();
        }

        return result.ToArray();
    }

    static bool isRunning(string p)
    {
        var found = targets(p);
        try { return found.Any(x => !x.HasExited); }
        finally { foreach (var x in found) x.Dispose(); }
    }

    static bool shutdown(string p)
    {
        var found = targets(p);
        bool closed = false;
        try
        {
            foreach (var x in found)
            {
                try
                {
                    if (x.HasExited) continue;
                    bool requested = x.CloseMainWindow();
                    if (!x.WaitForExit(10000))
                    {
                        if (!PathComparer.Equals(exe(x), binary(p))) throw new Exception("目标路径变化");
                        log(p + " 正常退出超时，结束该实例");
                        x.Kill();
                        if (!x.WaitForExit(5000)) throw new Exception("退出超时");
                        requested = true;
                    }
                    closed |= requested;
                }
                catch (InvalidOperationException) { if (!x.HasExited) throw; }
            }
        }
        finally { foreach (var x in found) x.Dispose(); }
        if (isRunning(p)) throw new Exception("目标已重新启动，未覆盖文件");
        return closed;
    }

    static void restart(string p)
    {
        if (!isRunning(p))
        {
            using (var proc = Process.Start(new ProcessStartInfo(binary(p), isEnd(p)?"":"--skip-startup-auto-run") { WorkingDirectory = p, UseShellExecute = true }))
            {
                if (proc != null)
                    try
                    {
                        proc.WaitForInputIdle(12000);
                    }
                    catch
                    {
                    }
            }
        }

        for (int i = 0; i < 50; i++)
        {
            System.Threading.Thread.Sleep(350);
            var liveNow = targets(p);
            bool ready = liveNow.Any(x => x.MainWindowHandle != IntPtr.Zero);
            foreach (var x in liveNow)
                x.Dispose();
            if (ready)
            {
                log(p + " 已重启");
                return;
            }
        }

        throw new Exception("未检测到重启后的窗口");
    }

    static bool differs(string stage, string p)
    {
        foreach (var f in Directory.GetFiles(stage, "*", SearchOption.AllDirectories))
        {
            var r = f.Substring(stage.Length + 1);
            var dest = safe(p, r);
            guard(dest);
            if (!same(f, dest))
                return true;
        }

        return false;
    }

    int apply(string stage, Target item, bool appUpdate)
    {
        string p = item.Dir;
        ensureUnchanged(item);
        if (!differs(stage, p)) return 0;
        ensureUnchanged(item);
        bool reopen = false;
        try
        {
            if (isRunning(p))
            {
                if (!item.Running) throw new IOException("下载期间程序已启动，为避免中断任务已跳过");
                say(item.Name + "  ·  正在退出…");
                reopen = shutdown(p);
            }
            ensureUnchanged(item);
            say(item.Name + "  ·  正在备份并安装…");
            int n = install(stage, p, !appUpdate);
            log(p + " 写入 " + n + " 个文件，版本 " + ver(p) + (item.End ? "（含资源）" : "，资源 " + date(p)) +
                (reopen ? "" : "，保持关闭"));
            return n;
        }
        finally
        {
            if (reopen && inspect(item.Exe).Usable)
            {
                say(item.Name + "  ·  正在重新启动…");
                restart(p);
            }
        }
    }

    async void run(int mode)
    {
        try { await execute(mode); }
        catch (Exception ex) { say("操作未完成。" + ex.Message); log(ex.ToString()); }
    }

    async Task execute(int mode, bool savedOnly = false)
    {
        if (busy)
            return;
        if (mode == 0)
        {
            scan();
            return;
        }

        if (mode == 4)
        {
            Process.Start(home);
            return;
        }

        resultCode = 0;
        var selected = operationTargets(savedOnly);
        var items = selected.Where(t => t.Usable).ToArray();
        int invalid = selected.Length - items.Length;
        foreach (var t in selected.Where(t => !t.Usable)) log("跳过 " + t.Dir + " " + t.Problem);
        if (invalid > 0) resultCode = 1;
        if (items.Length == 0)
        {
            say(invalid > 0 ? "所选路径均失效或受保护，未执行操作。" : "请先勾选要处理的实例。");
            log(status.Text);
            resultCode = 2;
            return;
        }

        cancel = false;
        busy = true;
        bar.Visibility = Visibility.Visible;
        count();
        foreach (var b in actions)
            b.IsEnabled = false;
        list.IsEnabled = false;
        int done = 0, skipped = invalid;
        var errors = new List<string>();
        var notes = new List<string>();
        if (invalid > 0) notes.Add(invalid + " 个路径失效或受保护");
        try
        {
            log("开始 " + mode + " " + String.Join(" | ", items.Select(t => t.Dir)));
            if (mode == 7)
            {
                stop.Visibility = Visibility.Visible;
                await checkOnly(items);
                return;
            }
            checks.Clear();
            foreach (var end in items.Where(t => t.End))
            {
                try
                {
                    stop.Visibility = Visibility.Visible;
                    if (await Task.Run(() => updateEnd(end, mode, notes))) done++; else skipped++;
                }
                catch (Exception ex)
                {
                    if (!cancel) { errors.Add(Path.GetFileName(end.Dir) + " " + ex.Message); log(ex.ToString()); }
                }
                if (cancel) return;
            }
            var maa = items.Where(t => !t.End).ToArray();
            if (maa.Length == 0) return;
            var sources = mode != 3 ? new Target[0] :
                catalog().Where(t => t.Usable && !t.End && !maa.Any(m => PathComparer.Equals(m.Dir, t.Dir)))
                .OrderByDescending(t => t.Resources).ToArray();
            Asset asset = null;
            Version v = null;
            string resZip = null, coreZip = null;
            stop.Visibility = Visibility.Visible;
            if (mode == 6 || mode == 2)
            {
                say("正在检查官方稳定版…");
                try
                {
                    asset = await Task.Run(() => latest(out v));
                }
                catch (Exception ex)
                {
                    if (mode != 6)
                        throw;
                    errors.Add("本体检查失败：" + ex.Message);
                    v = null;
                }
            }

            if (cancel)
                throw new OperationCanceledException();
            // A desktop quick update needs only metadata when all saved MAA copies
            // are current. The window's update actions still check file contents.
            if (savedOnly && mode == 6 && asset != null)
            {
                say("正在核对已记住的 MAA 资源时间…");
                string stamp = null;
                try { stamp = await Task.Run(() => latestResourceStamp()); }
                catch (Exception ex)
                {
                    if (cancel) throw;
                    log("资源时间查询失败，继续核对完整资源包。" + ex.Message);
                }
                if (cancel) throw new OperationCanceledException();
                if (stamp != null)
                {
                    var current = maa.Where(t => new Version(t.Version) >= v &&
                        String.CompareOrdinal(t.Resources, stamp) >= 0).ToArray();
                    foreach (var t in current)
                        log(t.Dir + " 本体 v" + t.Version + "，资源 " + t.Resources + "，无需更新");
                    skipped += current.Length;
                    maa = maa.Except(current).ToArray();
                    if (maa.Length == 0) return;
                }
            }
            if (mode == 6 || mode == 1 || mode == 5)
            {
                if (mode == 5)
                {
                    resZip = Path.Combine(home, "MaaResource-main.zip");
                    if (!File.Exists(resZip))
                        throw new Exception("暂无离线包，请先更新资源。");
                }
                else
                    try
                    {
                        resZip = await Task.Run(() => download("https://codeload.github.com/MaaAssistantArknights/MaaResource/zip/refs/heads/main", "MaaResource-main.zip", 0));
                    }
                    catch (Exception ex)
                    {
                        if (cancel)
                            throw;
                        errors.Add("资源下载失败：" + ex.Message);
                        var local = Path.Combine(home, "MaaResource-main.zip");
                        if (File.Exists(local))
                        {
                            resZip = local;
                            notes.Add("使用已有缓存");
                        }
                    }
            }

            if (cancel)
                throw new OperationCanceledException();
            if (asset != null && maa.Any(t => new Version(t.Version) < v))
            {
                try
                {
                    coreZip = await Task.Run(() => download(asset.browser_download_url, asset.name, asset.size, asset));
                }
                catch (Exception ex)
                {
                    if (cancel)
                        throw;
                    errors.Add("本体下载失败：" + ex.Message);
                }
            }

            stop.Visibility = Visibility.Collapsed;
            if (cancel)
                throw new OperationCanceledException();
            foreach (var item in maa)
            {
                string p = item.Dir;
                string stage = Path.Combine(home, Guid.NewGuid().ToString("N"));
                try
                {
                    Directory.CreateDirectory(stage);
                    ensureUnchanged(item);
                    string before = item.Version;
                    bool appUpdate = coreZip != null && new Version(before) < v;
                    say(Path.GetFileName(p) + "  ·  正在核对更新包…");
                    if (mode == 3)
                    {
                        var src = sources.FirstOrDefault(x => x.Version == before && String.CompareOrdinal(x.Resources, item.Resources) > 0);
                        if (src == null)
                            throw new Exception("没有较新的同版本来源，请只勾选较旧的目标。");
                        ensureUnchanged(src);
                        await Task.Run(() => sync(src.Dir, stage));
                        ensureUnchanged(src);
                    }
                    else
                    {
                        if (appUpdate)
                        {
                            await Task.Run(() => unpack(coreZip, stage, false));
                            if (new Version(ver(stage)) != v)
                                throw new Exception("本体版本校验失败");
                        }

                        if (resZip != null)
                        {
                            using (var z = ZipFile.OpenRead(resZip))
                            using (var reader = new StreamReader(z.GetEntry("MaaResource-main/resource/version.json").Open()))
                            {
                                var stamp = resourceStamp(reader.ReadToEnd());
                                if (String.CompareOrdinal(stamp, date(p)) >= 0 && (!appUpdate || String.CompareOrdinal(stamp, date(stage)) >= 0))
                                {
                                    await Task.Run(() => unpack(resZip, stage, true, appUpdate));
                                    if (date(stage) != stamp)
                                        throw new Exception("资源包校验失败");
                                }
                                else if (!appUpdate)
                                {
                                    skipped++;
                                    log(p + " 资源较新，跳过");
                                    continue;
                                }
                            }
                        }
                        else if (!appUpdate)
                        {
                            if (mode == 2 && asset != null && new Version(before) >= v)
                                skipped++;
                            continue;
                        }
                    }

                    int written = await Task.Run(() => apply(stage, item, appUpdate));
                    if (written == 0)
                    {
                        skipped++;
                        log(p + " 无差异");
                    }
                    else
                        done++;
                }
                catch (Exception ex)
                {
                    errors.Add(Path.GetFileName(p) + " " + ex.Message);
                    log(p + " " + ex);
                }
                finally
                {
                    try
                    {
                        if (Directory.Exists(stage))
                            Directory.Delete(stage, true);
                    }
                    catch
                    {
                    }
                }
            }
        }
        catch (Exception ex)
        {
            if (!cancel)
                errors.Add(ex.Message);
        }
        finally
        {
            string checkMessage = status.Text;
            pending = null;
            stop.Visibility = Visibility.Collapsed;
            busy = false;
            bar.Visibility = Visibility.Collapsed;
            foreach (var b in actions)
                b.IsEnabled = true;
            list.IsEnabled = true;
            try
            {
                scan();
            }
            catch
            {
                count();
            }

            if (errors.Count > 0 || cancel) resultCode = 1;
            string msg = cancel ? "已取消操作。" :
                mode == 7 ? (errors.Count > 0 ? "检查未完成。" : checkMessage) :
                "已更新 " + done + " 份，跳过 " + skipped + " 份。";
            if (errors.Count > 0) msg += "  " + String.Join("  ·  ", errors);
            if (notes.Count > 0) msg += "  " + String.Join("  ·  ", notes);
            say(msg);
            log(msg);
        }
    }

    [STAThread]
    static void Main(string[] args)
    {
        ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
        Directory.CreateDirectory(home);
        System.Threading.ThreadPool.SetMinThreads(24, 24);
        var app = new Application();
        if (args.Length == 1 && args[0] == "--bench")
        {
            try
            {
                new Helper().benchmark(Environment.CurrentDirectory);
            }
            catch (Exception ex)
            {
                Console.WriteLine(ex);
                Environment.ExitCode = 1;
            }

            return;
        }

        bool first;
        using (var m = new System.Threading.Mutex(true, "MaaPcHelper_v1", out first))
        {
            if (first)
            {
                try
                {
                    if (args.Length == 1 && (args[0] == "--update-saved" || args[0] == "--check-saved"))
                    {
                        app.ShutdownMode = ShutdownMode.OnExplicitShutdown;
                        int mode = args[0] == "--check-saved" ? 7 : 6;
                        app.Dispatcher.BeginInvoke(new Action(() => startQuick(app, mode)));
                        Environment.ExitCode = app.Run();
                    }
                    else app.Run(new Helper());
                }
                catch (Exception error)
                {
                    File.WriteAllText(Path.Combine(home, "window-error.log"), error.ToString());
                    Environment.ExitCode = 1;
                    MessageBox.Show(error.Message);
                }
            }
            else
            {
                Environment.ExitCode = 3;
                MessageBox.Show("助手已在运行，请在现有窗口操作或等待当前任务完成。");
            }
        }
    }
}
