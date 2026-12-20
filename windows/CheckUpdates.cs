using System;
using System.IO;
using System.Linq;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Collections.Generic;
using System.Web.Script.Serialization;
using System.Windows;
using System.Windows.Controls;
using TrayIcon = System.Windows.Forms.NotifyIcon;

partial class Helper
{
    sealed class CheckField
    {
        public string Label, Detail;
        public bool Update, Failed;
    }

    sealed class CheckResult
    {
        public string Version, Resources;
        public CheckField Core, Resource;
    }

    readonly Dictionary<string,CheckResult> checks = new Dictionary<string,CheckResult>(PathComparer);
    TrayIcon tray;
    int resultCode;

    CheckResult resultFor(Target t)
    {
        CheckResult value;
        return t.Usable && checks.TryGetValue(t.Exe, out value) &&
            value.Version == t.Version && value.Resources == t.Resources ? value : null;
    }

    static void showCheck(StackPanel box, CheckField f)
    {
        var label = add(box, txt(f.Label, 12, f.Failed ? "A14114" : f.Update ? "2054BE" : "087555", true), 0, 2);
        label.ToolTip = f.Detail;
    }

    static CheckField compare(int delta, string available, string description)
    {
        return new CheckField
        {
            Label = delta > 0 ? "可更新至 " + available : delta < 0 ? "本机较新" : "已是最新",
            Detail = description + available, Update = delta > 0
        };
    }

    static CheckField failed(Exception ex)
    {
        return new CheckField { Failed = true, Label = "检查失败", Detail = ex.Message };
    }

    static string resourceStamp(string json)
    {
        var match = Regex.Match(json, @"""last_updated""\s*:\s*""(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)(?:\.\d+)?""");
        DateTime parsed;
        if (!match.Success || !DateTime.TryParseExact(match.Groups[1].Value, "yyyy-MM-dd HH:mm:ss",
            System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.None, out parsed))
            throw new InvalidDataException("资源版本时间无效");
        return match.Groups[1].Value;
    }

    // Check only the official metadata. No package, staging directory or target writes.
    string latestResourceStamp()
    {
        // Release checks already connect to api.github.com. Reuse that route first;
        // the raw host remains available when the API is rate-limited.
        try
        {
            using (var response = get("https://api.github.com/repos/MaaAssistantArknights/MaaResource/contents/resource/version.json?ref=main", this))
            using (var reader = new StreamReader(response.GetResponseStream()))
            {
                var json = new JavaScriptSerializer().Deserialize<Dictionary<string,object>>(reader.ReadToEnd());
                return resourceStamp(Encoding.UTF8.GetString(Convert.FromBase64String((string)json["content"])));
            }
        }
        catch
        {
            if (cancel) throw;
            using (var response = get("https://raw.githubusercontent.com/MaaAssistantArknights/MaaResource/main/resource/version.json", this))
            using (var reader = new StreamReader(response.GetResponseStream()))
                return resourceStamp(reader.ReadToEnd());
        }
    }

    async Task checkOnly(Target[] items)
    {
        checks.Clear();
        int updates = 0, failures = 0;
        Version stable = null;
        string stamp = null;
        Exception coreError = null, resourceError = null;
        var endTags = new Dictionary<bool,string>();
        var endErrors = new Dictionary<bool,Exception>();
        if (items.Any(t => !t.End))
        {
            say("正在检查 MAA 稳定版和官方资源时间…");
            var core = Task.Run(() => { Version v; latest(out v); return v; });
            var resources = Task.Run(() => latestResourceStamp());
            try { stable = await core; } catch (Exception ex) { coreError = ex; }
            try { stamp = await resources; } catch (Exception ex) { resourceError = ex; }
        }
        foreach (bool preview in items.Where(t => t.End).Select(t => t.Preview).Distinct())
        {
            if (cancel) return;
            say("正在检查 MaaEnd " + (preview ? "公测版" : "正式版") + "（含资源）…");
            try { endTags[preview] = await Task.Run(() => releaseTag(latestEnd(preview))); }
            catch (Exception ex) { endErrors[preview] = ex; }
        }
        if (cancel) return;
        foreach (var t in items)
        {
            var r = new CheckResult { Version = t.Version, Resources = t.Resources };
            try
            {
                ensureUnchanged(t);
                if (t.End)
                {
                    if (endErrors.ContainsKey(t.Preview)) throw endErrors[t.Preview];
                    string tag = endTags[t.Preview];
                    r.Core = compare(rank(tag).CompareTo(rank(t.Version)), tag, "渠道版本 ");
                    r.Resource = new CheckField { Label = "随本体更新", Detail = "MaaEnd 本体与资源使用同一发布包" };
                }
                else
                {
                    r.Core = coreError == null ? compare(stable.CompareTo(new Version(t.Version)), "v" + stable, "官方稳定版 ") : failed(coreError);
                    r.Resource = resourceError == null ? compare(String.CompareOrdinal(stamp, t.Resources), stamp.Substring(5, 11), "官方资源时间 ") : failed(resourceError);
                    if (resourceError == null) r.Resource.Detail = "官方资源时间 " + stamp;
                }
            }
            catch (Exception ex) { r.Core = r.Resource = failed(ex); }
            checks[t.Exe] = r;
            if (r.Core.Update || r.Resource.Update) updates++;
            if (r.Core.Failed || r.Resource.Failed) failures++;
            log("检查 " + t.Dir + "  本体 v" + t.Version + " " + r.Core.Label + "（" + r.Core.Detail + "）  " +
                t.Resources + " " + r.Resource.Label + "（" + r.Resource.Detail + "）");
        }
        if (failures > 0) resultCode = 1;
        say("已检查 " + items.Length + " 份，" + updates + " 份可更新" +
            (failures > 0 ? "，" + failures + " 份检查不完整" : "") + "。未改动安装文件。");
    }

    async Task runQuick(int mode)
    {
        watch.Stop();
        using (var icon = System.Drawing.Icon.ExtractAssociatedIcon(System.Reflection.Assembly.GetExecutingAssembly().Location))
        using (var notify = new TrayIcon { Icon = icon, Text = "MAA 更新助手", Visible = true })
        {
            tray = notify;
            string title = mode == 7 ? "MAA 检查更新" : "MAA 一键更新";
            try
            {
                if (readProblem != null || saved.Count == 0)
                {
                    resultCode = 2;
                    say(readProblem ?? "还没有记住路径。请在 MAA 更新助手中添加或勾选程序并记住路径。");
                    log(status.Text);
                }
                else
                {
                    notify.ShowBalloonTip(2500, title, "正在处理已记住的 " + saved.Count + " 个路径。", System.Windows.Forms.ToolTipIcon.Info);
                    await execute(mode, true);
                }
            }
            catch (Exception ex) { resultCode = 1; say("未能完成操作。" + ex.Message); log(ex.ToString()); }
            string message = status.Text;
            if (message.Length > 210) message = message.Substring(0, 210) + "… 详见更新记录。";
            notify.ShowBalloonTip(4500, title, message, resultCode == 0 ? System.Windows.Forms.ToolTipIcon.Info : System.Windows.Forms.ToolTipIcon.Warning);
            await Task.Delay(4500);
            tray = null;
        }
    }

    static async void startQuick(Application app, int mode)
    {
        int code = 1;
        try
        {
            var helper = new Helper();
            await helper.runQuick(mode);
            code = helper.resultCode;
        }
        catch (Exception ex) { log("快捷操作失败 " + ex); }
        finally { app.Shutdown(code); }
    }
}
