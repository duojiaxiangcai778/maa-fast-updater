using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Runtime.InteropServices;
using System.Windows;
using System.Web.Script.Serialization;
using System.Windows.Controls;
using Microsoft.Win32;

partial class Helper
{
    // Store the executable name as well as its directory. A different application
    // later occupying the same directory must never inherit its update selection.
    static readonly StringComparer PathComparer = StringComparer.OrdinalIgnoreCase;
    static string savedFile { get { return Path.Combine(home, "remembered-paths.json"); } }
    Dictionary<string,string> saved = new Dictionary<string,string>(PathComparer);
    string readProblem;
    bool scanned;
    Button rememberButton, forgetButton, checkButton;
    TextBlock savedCount;
    const string defaultHint = "未运行的实例更新后保持关闭。运行中的实例有改动时会退出并重启。";

    sealed class Target
    {
        public string Dir, Exe, Version, Resources, Problem;
        public bool End, Running, Saved, Preview;
        public bool Usable { get { return String.IsNullOrEmpty(Problem); } }
        public string Name
        {
            get
            {
                string name = Path.GetFileName(Dir);
                if (End) return Problem == "修改版已保护" ? "MaaEnd 修改版" : "MaaEnd · 终末地";
                if (name == "MAA-win-x64雷电") return "雷电模拟器";
                if (name == "MAA-win-x64-mumu") return "MuMu 模拟器";
                return name;
            }
        }
        public string Signature
        {
            get { return String.Join("|", Exe, Version, Resources, Problem, Running.ToString(), Saved.ToString()); }
        }
    }

    static string normalizedExe(string file)
    {
        if (String.IsNullOrWhiteSpace(file) || file.Length > 1024 || file.Length < 4 ||
            !Char.IsLetter(file[0]) || file[1] != ':' || (file[2] != '\\' && file[2] != '/') ||
            file.IndexOf(':', 2) >= 0 || file.IndexOfAny(new[] { '*', '?', '|' }) >= 0)
            throw new InvalidDataException("请选择本机安装目录中的 MAA.exe 或 MaaEnd.exe。");
        string full = Path.GetFullPath(file);
        string leaf = Path.GetFileName(full);
        string dir = Path.GetDirectoryName(full);
        if ((!PathComparer.Equals(leaf, "MAA.exe") && !PathComparer.Equals(leaf, "MaaEnd.exe")) ||
            PathComparer.Equals(dir, Path.GetPathRoot(full)))
            throw new InvalidDataException("请选择 MAA.exe 或 MaaEnd.exe，不要选择启动脚本。");
        return full;
    }

    // Resolve only paths explicitly chosen by the user. Never launch a link or run its arguments.
    static string chosenProgram(string input)
    {
        if (!PathComparer.Equals(Path.GetExtension(input), ".lnk")) return normalizedExe(input);
        if (!Path.IsPathRooted(input) || input.StartsWith(@"\\") || !File.Exists(input))
            throw new InvalidDataException("请选择本机快捷方式。");
        object shell = null, link = null;
        try
        {
            shell = Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell", true));
            link = ((dynamic)shell).CreateShortcut(input);
            string target = ((dynamic)link).TargetPath;
            if (PathComparer.Equals(Path.GetFileName(target), "wscript.exe"))
            {
                string launcher = ((string)((dynamic)link).Arguments).Trim().Trim('"');
                if (!launcher.EndsWith(@"\launcher\start-hidden.vbs", StringComparison.OrdinalIgnoreCase) ||
                    launcher.IndexOf('"') >= 0 || !Path.IsPathRooted(launcher) || launcher.StartsWith(@"\\") || !File.Exists(launcher))
                    throw new InvalidDataException("无法识别此启动器，请直接选择 MaaEnd.exe。");
                target = Path.Combine(Path.GetDirectoryName(Path.GetDirectoryName(launcher)), "MaaEnd.exe");
            }
            return normalizedExe(target);
        }
        finally
        {
            if (link != null) Marshal.ReleaseComObject(link);
            if (shell != null) Marshal.ReleaseComObject(shell);
        }
    }

    static Dictionary<string,string> readSaved()
    {
        var result = new Dictionary<string,string>(PathComparer);
        if (!File.Exists(savedFile)) return result;
        if (new FileInfo(savedFile).Length > 1024 * 1024) throw new InvalidDataException("路径文件过大");
        var files = new JavaScriptSerializer().Deserialize<string[]>(File.ReadAllText(savedFile));
        if (files == null) throw new InvalidDataException("路径列表为空或格式错误");
        foreach (string file in files)
        {
            string exePath = normalizedExe(file);
            string dir = Path.GetDirectoryName(exePath);
            if (result.ContainsKey(dir) && !PathComparer.Equals(result[dir], exePath))
                throw new InvalidDataException("同一目录不能保存两种程序。");
            result[dir] = exePath;
        }
        return result;
    }

    static void writeSaved(Dictionary<string,string> paths)
    {
        string temp = savedFile + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            string json = new JavaScriptSerializer().Serialize(paths.Values.OrderBy(x => x, PathComparer).ToArray());
            File.WriteAllText(temp, json, new UTF8Encoding(false));
            publish(temp, savedFile);
        }
        finally { if (File.Exists(temp)) File.Delete(temp); }
    }

    static Target inspect(string file)
    {
        string path = normalizedExe(file);
        string p = Path.GetDirectoryName(path);
        var t = new Target { Dir = p, Exe = path, End = PathComparer.Equals(Path.GetFileName(path), "MaaEnd.exe") };
        try
        {
            if (!File.Exists(path)) t.Problem = "路径失效";
            else if (File.Exists(Path.Combine(p, t.End ? "MAA.exe" : "MaaEnd.exe"))) t.Problem = "目录含两种程序";
            else
            {
                guard(path);
                if (t.End)
                {
                    if (!File.Exists(Path.Combine(p, "interface.json"))) t.Problem = "缺少 interface.json";
                    else if (!officialEnd(p)) t.Problem = "修改版已保护";
                    else if (!Directory.Exists(Path.Combine(p, "resource")) || !Directory.Exists(Path.Combine(p, "maafw")))
                        t.Problem = "安装不完整";
                    else
                    {
                        t.Version = endVersion(p);
                        t.Preview = beta(p);
                        t.Resources = t.Preview ? "公测版 · 含资源" : "正式版 · 含资源";
                    }
                }
                else if (!File.Exists(Path.Combine(p, "MaaCore.dll")) || !File.Exists(p + marker))
                    t.Problem = "安装不完整";
                else
                {
                    t.Version = ver(p);
                    t.Resources = date(p);
                    Version parsed;
                    if (!Version.TryParse(t.Version, out parsed) || t.Resources == "") t.Problem = "无法识别版本";
                }
            }
        }
        catch (Exception ex) { t.Problem = "读取失败"; t.Resources = ex.Message; }
        return t;
    }

    static void ensureUnchanged(Target original)
    {
        var current = inspect(original.Exe);
        if (!current.Usable) throw new IOException(current.Problem + "，已跳过");
        if (current.Version != original.Version || current.Resources != original.Resources)
            throw new IOException("本体、资源或渠道已变化，请重新检查");
    }

    IEnumerable<Target> catalog()
    {
        var running = new HashSet<string>(live(), PathComparer);
        var allFiles = new Dictionary<string,string>(saved, PathComparer);
        foreach (var dir in running)
        {
            if (allFiles.ContainsKey(dir)) continue;
            try { allFiles[dir] = normalizedExe(binary(dir)); }
            catch (InvalidDataException) { continue; }
        }
        foreach (var pair in allFiles.OrderBy(x => x.Key, PathComparer))
        {
            var t = inspect(pair.Value);
            t.Saved = saved.ContainsKey(pair.Key);
            t.Running = running.Contains(pair.Key) && File.Exists(t.Exe);
            yield return t;
        }
    }

    IEnumerable<Target> checkedTargets()
    {
        return rows().Where(c => c.IsChecked == true).Select(c => (Target)c.Tag);
    }

    Target[] operationTargets(bool savedOnly)
    {
        if (!savedOnly) return checkedTargets().ToArray();
        // A quick update must never adopt a newly detected, unsaved instance.
        return rows().Select(c => (Target)c.Tag).Where(t => t.Saved).ToArray();
    }

    void count()
    {
        var picked = checkedTargets().ToArray();
        int usable = picked.Count(t => t.Usable);
        summary.Text = "已选 " + picked.Length + " / " + rows().Count();
        savedCount.Text = "已记住 " + saved.Count + " 份";
        all.IsEnabled = !busy && rows().Any();
        rememberButton.IsEnabled = !busy && readProblem == null && usable > 0;
        forgetButton.IsEnabled = !busy && readProblem == null && picked.Any(t => t.Saved);
        checkButton.IsEnabled = !busy && usable > 0;
        foreach (var b in updateButtons) b.IsEnabled = !busy && usable > 0;
    }

    void changeSaved(bool remove, string[] files)
    {
        if (busy || readProblem != null) { if (readProblem != null) say(readProblem); return; }
        try
        {
            var next = new Dictionary<string,string>(saved, PathComparer);
            var touched = new HashSet<string>(PathComparer);
            string issue = null;
            int ignored = 0;
            foreach (string file in files)
            {
                try
                {
                    string normalized = remove ? normalizedExe(file) : chosenProgram(file);
                    string dir = Path.GetDirectoryName(normalized);
                    if (remove)
                    {
                        if (next.Remove(dir)) touched.Add(dir);
                        continue;
                    }
                    var item = inspect(normalized);
                    if (!item.Usable) throw new InvalidDataException(item.Problem);
                    next[dir] = normalized;
                    touched.Add(dir);
                }
                catch (Exception ex) { ignored++; issue = ex.Message; }
            }
            if (touched.Count > 0)
            {
                writeSaved(next);
                saved = next;
                scan();
                if (!remove)
                    foreach (var c in rows())
                        if (touched.Contains(((Target)c.Tag).Dir)) c.IsChecked = true;
            }
            string msg = remove ? "已忘记 " + touched.Count + " 个路径，安装文件未改动。" :
                "已记住 " + touched.Count + " 个路径，程序关闭时也能检查和更新。";
            if (ignored > 0) msg = "已记住 " + touched.Count + " 个路径，跳过 " + ignored + " 个。" + issue;
            say(msg);
        }
        catch (Exception ex) { say("路径保存失败，原记录已保留。" + ex.Message); }
    }

    void pickPrograms()
    {
        var dialog = new OpenFileDialog
        {
            Title = "选择 MAA、MaaEnd 程序或桌面快捷方式",
            Filter = "程序和快捷方式|MAA.exe;MaaEnd.exe;*.lnk|快捷方式 (*.lnk)|*.lnk|应用程序 (*.exe)|*.exe",
            Multiselect = true, CheckFileExists = true, DereferenceLinks = false,
            InitialDirectory = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory)
        };
        if (dialog.ShowDialog(this) == true) changeSaved(false, dialog.FileNames);
    }

    void enablePathDrop()
    {
        AllowDrop = true;
        PreviewDragOver += delegate(object sender, DragEventArgs e)
        {
            e.Effects = !busy && readProblem == null && e.Data.GetDataPresent(DataFormats.FileDrop) ?
                DragDropEffects.Copy : DragDropEffects.None;
            e.Handled = true;
        };
        PreviewDrop += delegate(object sender, DragEventArgs e)
        {
            var files = e.Data.GetData(DataFormats.FileDrop) as string[];
            if (!busy && files != null && files.Length > 0) changeSaved(false, files);
            e.Handled = true;
        };
    }

    void scan(bool auto = false)
    {
        if (!auto)
        {
            try { saved = readSaved(); readProblem = null; }
            catch (Exception ex)
            {
                readProblem = "无法读取 remembered-paths.json，已保留原文件。请检查后刷新。";
                log(readProblem + " " + ex.Message);
                saved.Clear();
            }
        }
        var items = catalog().ToArray();
        var old = rows().Select(c => (Target)c.Tag).ToArray();
        if (auto && scanned && old.Select(t => t.Signature).SequenceEqual(items.Select(t => t.Signature))) return;
        var keep = new HashSet<string>(checkedTargets().Select(t => t.Exe), PathComparer);
        var next = items.Select(row).ToArray();
        list.Children.Clear();
        foreach (var c in next)
        {
            var t = (Target)c.Tag;
            list.Children.Add(c);
            c.IsChecked = keep.Contains(t.Exe) ||
                (t.Usable && ((!scanned && t.Saved) || (old.Length == 0 && items.Length == 1)));
        }
        if (items.Length == 0)
        {
            var empty = add(list, stack(), 16, 38);
            add(empty, txt("还没有可更新的实例", 17, "254672", true));
            add(empty, txt("可添加或拖入程序、桌面快捷方式，也可以勾选运行中的实例后点「记住路径」。", 14, "526883"), 0, 9);
        }
        scanned = true;
        count();
        if (!auto) cacheInfo();
        if (!auto || old.Length == 0) say(readProblem ?? defaultHint);
    }
}
