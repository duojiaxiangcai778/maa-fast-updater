using System;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Diagnostics;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;

class Regression
{
    [STAThread]
    static int Main()
    {
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        app.Startup += async delegate
        {
            try { await Helper.RunTests(); app.Shutdown(0); }
            catch (Exception ex) { Console.Error.WriteLine(ex); app.Shutdown(1); }
        };
        return app.Run();
    }
}

partial class Helper
{
    static int assertions;
    static void expect(bool pass, string message)
    {
        if (!pass) throw new Exception("FAIL: " + message);
        Console.WriteLine("PASS " + (++assertions) + " " + message);
    }

    static void rejects(Action action, string message)
    {
        try { action(); }
        catch { expect(true, message); return; }
        throw new Exception("Expected rejection: " + message);
    }

    static void putFile(string file, string content)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(file));
        File.WriteAllText(file, content);
    }

    static string versionJson(int day)
    {
        return "{\"last_updated\":\"2026-01-" + day.ToString("00") + " 12:00:00.000\"}";
    }

    static string makeTestApp(string root, string name, bool end = false)
    {
        string p = Path.Combine(root, name);
        Directory.CreateDirectory(Path.Combine(p, "resource"));
        File.Copy(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "Fixture.exe"),
            Path.Combine(p, end ? "MaaEnd.exe" : "MAA.exe"));
        if (end)
        {
            Directory.CreateDirectory(Path.Combine(p, "maafw"));
            putFile(Path.Combine(p, "interface.json"), endJson("v3.5.1-beta.2"));
        }
        else
        {
            putFile(Path.Combine(p, "MaaCore.dll"), "test only");
            putFile(p + marker, versionJson(1));
        }
        putFile(Path.Combine(p, @"config\local.txt"), "keep");
        return p;
    }

    static string endJson(string version)
    {
        return "{\"name\":\"MaaEnd\",\"github\":\"https://github.com/MaaEnd/MaaEnd\",\"version\":\"" + version + "\"}";
    }

    void selectOnly(params string[] dirs)
    {
        foreach (var c in rows()) c.IsChecked = dirs.Contains(((Target)c.Tag).Dir, PathComparer);
        if (checkedTargets().Count() != dirs.Length) throw new Exception("Unexpected test selection");
    }

    static void clickTest(Button b)
    {
        if (!b.IsEnabled) throw new Exception("Test button disabled");
        b.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
    }

    static Process startFixture(string p)
    {
        var proc = Process.Start(new ProcessStartInfo(binary(p)) { WorkingDirectory = p, UseShellExecute = false });
        if (!proc.WaitForInputIdle(6000)) throw new Exception("Fixture not ready");
        return proc;
    }

    static void testZip(string zip, int day)
    {
        using (var file = ZipFile.Open(zip, ZipArchiveMode.Create))
        {
            using (var w = new StreamWriter(file.CreateEntry("MaaResource-main/resource/version.json").Open()))
                w.Write(versionJson(day));
            using (var w = new StreamWriter(file.CreateEntry("MaaResource-main/resource/test.json").Open()))
                w.Write("fresh");
        }
    }

    internal static async Task RunTests()
    {
        string folder = Path.GetFullPath(AppDomain.CurrentDomain.BaseDirectory);
        if (!PathComparer.Equals(new DirectoryInfo(folder).Name, ".work")) throw new Exception("Run via tests/run.cmd");
        string root = Path.Combine(folder, "test-" + Guid.NewGuid().ToString("N"));
        home = Path.Combine(root, "data");
        Directory.CreateDirectory(home);
        string a = makeTestApp(root, "模拟器 A");
        string b = makeTestApp(root, "模拟器 B");
        string end = makeTestApp(root, "MaaEnd", true);
        string mod = makeTestApp(root, "MaaEnd mod", true);
        Directory.CreateDirectory(Path.Combine(mod, "resource_mod"));
        var h = new Helper();
        h.watch.Stop();
        try
        {
            expect(h.saved.Count == 0, "first run without saved paths");
            rejects(() => normalizedExe(@"..\MAA.exe"), "reject relative path");
            rejects(() => normalizedExe(@"D:\example\unrelated.exe"), "reject unrelated file");
            rejects(() => normalizedExe(@"\\server\share\MAA.exe"), "reject network location");
            expect(!inspect(binary(mod)).Usable, "protect customized MaaEnd");
            h.changeSaved(false, new[] { binary(mod), binary(a), binary(a).ToUpperInvariant() });
            expect(readSaved().Count == 1 && h.saved.ContainsKey(a), "case-insensitive de-duplication and protected app skipped");
            h.changeSaved(false, new[] { binary(b), binary(end) });
            expect(readSaved().Count == 3, "append while preserving previous selections");
            h.selectOnly(a, b);
            clickTest(h.rememberButton);
            expect(h.saved.Count == 3 && h.checkedTargets().Count() == 2, "multi-select remember retains other paths");
            h.scan(true);
            expect(h.checkedTargets().Count() == 2, "timer preserves selection");
            h.Close();
            h = new Helper();
            h.watch.Stop();
            expect(h.checkedTargets().Count(t => t.Saved && !t.Running) == 3, "reopen with all saved apps closed");
            var proxyRoute = new Route { Proxy = new System.Net.WebProxy("http://localhost:7890"), Speed = 2 };
            var directRoute = new Route { Speed = 3 };
            var choices = new[] { proxyRoute, directRoute, new Route() };
            expect(orderedRoutes(choices).Length == 2 && orderedRoutes(choices)[0] == directRoute, "choose fastest valid route");
            proxyRoute.Speed = 3;
            expect(orderedRoutes(choices)[0] == proxyRoute, "prefer proxy for equal speed");
            h.selectOnly(a);
            Func<Button> startEnd = () => ((Grid)h.rows().Single(c => ((Target)c.Tag).Dir == end).Content)
                .Children.OfType<Button>().Single();
            clickTest(startEnd());
            for (int n = 0; n < 50 && !File.Exists(Path.Combine(end, "starts.txt")); n++) await Task.Delay(100);
            h.scan(true);
            expect(isRunning(end) && !isRunning(a) && PathComparer.Equals(h.checkedTargets().Single().Dir, a),
                "launch only the requested unchecked row and preserve selection");
            expect(!startEnd().IsEnabled, "disable launch for running instance");
            using (var launched = targets(end).Single()) launched.WaitForInputIdle(6000);
            shutdown(end);
            h.scan(true);
            expect(startEnd().IsEnabled, "re-enable launch after exit");
            h.selectOnly(a, b, end);
            clickTest(h.all);
            if (h.checkedTargets().Any()) clickTest(h.all);
            expect(!h.checkedTargets().Any() && !h.rememberButton.IsEnabled, "clear all disables remember");
            clickTest(h.all);
            expect(h.checkedTargets().Count(t => t.Saved) == 3, "select all includes closed installations");
            h.selectOnly(end);
            clickTest(h.forgetButton);
            expect(!readSaved().ContainsKey(end) && File.Exists(binary(end)), "forget removes only the record");
            using (var liveOnly = startFixture(end))
            {
                try
                {
                    h.scan(true);
                    h.selectOnly(end);
                    expect(h.operationTargets(false).Single().Dir == end &&
                        h.operationTargets(true).Length == 2 && !h.operationTargets(true).Any(t => t.Dir == end),
                        "quick update excludes an unsaved running app even if selected");
                    clickTest(h.rememberButton);
                    expect(h.operationTargets(true).Length == 3 && h.operationTargets(true).Any(t => t.Dir == end),
                        "remember a live app using the selection button");
                }
                finally { shutdown(end); }
            }
            h.scan(true);
            expect(h.checkedTargets().Single().Dir == end && !h.checkedTargets().Single().Running,
                "remembered running row stays selected after closure");
            h.changeSaved(false, new[] { binary(end) });
            h.selectOnly(b);
            File.Move(Path.Combine(b, "MAA.exe"), Path.Combine(b, "moved.exe"));
            h.scan(true);
            expect(!h.checkedTargets().Single().Usable && !h.checkButton.IsEnabled && h.forgetButton.IsEnabled,
                "stale entry remains removable and not updatable");
            expect(!((Grid)h.rows().Single(c => c.IsChecked == true).Content).Children.OfType<Button>().Single().IsEnabled,
                "disable launch for an invalid path");
            File.Move(Path.Combine(b, "moved.exe"), Path.Combine(b, "MAA.exe"));
            h.scan(true);
            expect(h.checkedTargets().Single().Usable, "restored path is usable again");
            string oldExe = binary(b);
            File.Move(oldExe, Path.Combine(b, "MaaEnd.exe"));
            h.scan(true);
            expect(!h.checkedTargets().Single().Usable && !h.checkedTargets().Single().End,
                "a different executable in that directory cannot inherit the saved application");
            File.Move(Path.Combine(b, "MaaEnd.exe"), oldExe);
            h.scan(true);
            var snapshot = inspect(binary(a));
            putFile(a + marker, versionJson(2));
            rejects(() => ensureUnchanged(snapshot), "reject resource change during download");

            string cached = Path.Combine(home, "MaaResource-main.zip");
            testZip(cached, 3);
            h.scan();
            h.selectOnly(a, b);
            await h.execute(5);
            expect(h.resultCode == 0 && date(a) == date(b) && date(a).StartsWith("2026-01-03"),
                "offline zip updates both closed MAA copies");
            expect(!File.Exists(Path.Combine(a, "starts.txt")) && !File.Exists(Path.Combine(b, "starts.txt")),
                "offline install launches neither executable");
            expect(File.ReadAllText(Path.Combine(a, @"config\local.txt")) == "keep", "preserve config");
            string previous = hashFile(rollbackFile(a));
            expect(!Directory.GetDirectories(root, "*.backup-*").Any() && File.Exists(rollbackFile(b))
                && rollbackFile(a) != rollbackFile(b), "separate helper-owned archives, no installation siblings");
            await h.execute(5);
            expect(h.resultCode == 0 && hashFile(rollbackFile(a)) == previous,
                "no-change install preserves last rollback archive");
            storageTests(root);
            string stage = Path.Combine(root, "end-stage");
            putFile(Path.Combine(stage, "interface.json"), endJson("v3.5.1-rc.1"));
            var endTarget = inspect(binary(end));
            string startsBeforeInstall = File.ReadAllText(Path.Combine(end, "starts.txt"));
            expect(h.apply(stage, endTarget, true) == 1 && endVersion(end) == "3.5.1-rc.1" &&
                !isRunning(end) && File.ReadAllText(Path.Combine(end, "starts.txt")) == startsBeforeInstall,
                "MaaEnd installation stays closed");
            rejects(() => h.apply(stage, endTarget, true), "reject changed MaaEnd version");
            expect(File.Exists(rollbackFile(end)) && hashFile(rollbackFile(a)) == previous,
                "MaaEnd does not displace an independent MAA backup");

            // Only the inert test fixture is ever started or stopped.
            string stageA = Path.Combine(root, "stage-a");
            putFile(stageA + marker, versionJson(4));
            var closed = inspect(binary(a));
            using (var proc = startFixture(a))
            {
                h.scan(true);
                expect(h.catalog().Count(t => PathComparer.Equals(t.Dir, a)) == 1 &&
                    h.catalog().Single(t => PathComparer.Equals(t.Dir, a)).Running,
                    "live and remembered entries merge");
                rejects(() => h.apply(stageA, closed, false), "do not interrupt an app started during download");
                expect(!proc.HasExited && date(a).StartsWith("2026-01-03"), "new activity remains untouched");
                var running = h.catalog().Single(t => PathComparer.Equals(t.Dir, a));
                expect(await Task.Run(() => h.apply(stageA, running, false)) == 1, "update running fixture");
                expect(proc.HasExited && isRunning(a) && File.ReadAllLines(Path.Combine(a, "starts.txt")).Length == 2 &&
                    File.ReadAllText(Path.Combine(a, "starts.txt")).Contains("--skip-startup-auto-run"),
                    "restart only the instance closed by the helper");
                var userClosed = h.catalog().Single(t => PathComparer.Equals(t.Dir, a));
                shutdown(a);
                putFile(stageA + marker, versionJson(5));
                expect(h.apply(stageA, userClosed, false) == 1 && !isRunning(a) &&
                    File.ReadAllLines(Path.Combine(a, "starts.txt")).Length == 2, "manual exit during download remains closed");
            }

            var batchTime = File.GetLastWriteTimeUtc(a + marker);
            string jp = Path.Combine(a, @"resource\global\YoStarJP\resource\version.json");
            putFile(jp, versionJson(5));
            File.SetLastWriteTimeUtc(jp, batchTime);
            for (int i = 0; i < 1000; ++i)
            {
                string file = Path.Combine(a, @"resource\test" + i + ".json");
                putFile(file, "{}"); File.SetLastWriteTimeUtc(file, batchTime);
            }
            h.scan();
            h.selectOnly(b);
            await h.execute(3);
            expect(h.resultCode == 0 && date(b) == date(a) && !isRunning(b),
                "closed same-version saved app is a valid local resource source");
            File.WriteAllText(savedFile, "{bad json");
            h.scan();
            h.changeSaved(false, new[] { binary(a) });
            expect(h.readProblem != null && File.ReadAllText(savedFile) == "{bad json", "do not overwrite malformed saved data");
            writeSaved(new System.Collections.Generic.Dictionary<string,string> { { a, binary(a) } });
            h.scan();
            expect(h.readProblem == null && h.saved.Count == 1, "reload fixed data");
            expect(!Directory.GetFiles(home, "*.tmp").Any(), "no pending temporary settings");
            Console.WriteLine("All " + assertions + " assertions passed.");
        }
        finally
        {
            h.Close();
            if (isRunning(a)) shutdown(a);
            if (isRunning(end)) shutdown(end);
            if (Path.GetDirectoryName(root).TrimEnd('\\') == folder.TrimEnd('\\') &&
                Path.GetFileName(root).StartsWith("test-") && Directory.Exists(root)) Directory.Delete(root, true);
        }
    }
}
