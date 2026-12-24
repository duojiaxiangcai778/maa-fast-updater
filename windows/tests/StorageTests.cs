using System;
using System.IO;
using System.IO.Compression;
using System.Linq;

partial class Helper
{
    static void fakeCore(string file)
    {
        using (var z = ZipFile.Open(file, ZipArchiveMode.Create))
        {
            foreach (var s in new[] { "MAA.exe", "MaaCore.dll", "resource/version.json" })
                using (var w = new StreamWriter(z.CreateEntry(s).Open())) w.Write("x");
        }
    }

    static void fakeEnd(string file, string version)
    {
        using (var z = ZipFile.Open(file, ZipArchiveMode.Create))
        {
            z.CreateEntry("MaaEnd.exe");
            z.CreateEntry("maafw/a");
            using (var w = new StreamWriter(z.CreateEntry("interface.json").Open())) w.Write(endJson(version));
        }
    }

    static void storageTests(string root)
    {
        string a = makeTestApp(root, @"one\同名");
        string b = makeTestApp(root, @"two\同名");
        string stage = Path.Combine(root, "storage-stage");
        string archive = rollbackFile(a);
        expect(archive != rollbackFile(b) && rollbackFile(a.ToUpperInvariant()) == archive, "path-based identity");
        int start = Directory.GetFiles(Path.Combine(home, "Backups")).Length;
        for (int i = 2; i <= 6; i++)
        {
            putFile(stage + marker, versionJson(i));
            putFile(Path.Combine(stage, "test.txt"), "change " + i);
            expect(install(stage, a, true) == 2 && Directory.GetFiles(Path.Combine(home, "Backups")).Length == start + 1,
                "one archive after update " + i);
            using (var zip = ZipFile.OpenRead(archive))
            using (var r = new StreamReader(zip.GetEntry("files/resource/version.json").Open()))
            using (var m = new StreamReader(zip.GetEntry("restore.json").Open()))
                expect(r.ReadToEnd() == versionJson(i - 1) && m.ReadToEnd().Contains("test.txt") &&
                    (zip.GetEntry("files/test.txt") != null) == (i > 2), "manifest plus previous contents " + i);
        }
        string before = hashFile(archive);
        expect(install(stage, a, true) == 0 && before == hashFile(archive), "no changes do not rotate");
        putFile(stage + marker, versionJson(7));
        putFile(Path.Combine(stage, "test.txt"), "would change");
        putFile(Path.Combine(stage, "added.json"), "new file");
        File.SetAttributes(a + marker, FileAttributes.ReadOnly);
        try { rejects(() => install(stage, a, true), "simulate late write failure"); }
        finally { File.SetAttributes(a + marker, FileAttributes.Normal); }
        expect(hashFile(archive) == before && !File.Exists(archive + ".pending") &&
            !File.Exists(archive + ".building") && !File.Exists(Path.Combine(a, "added.json")) &&
            File.ReadAllText(Path.Combine(a, "test.txt")) == "change 6" && date(a).StartsWith("2026-01-06"),
            "restore originals, remove additions and keep last good archive on failure");
        putFile(archive + ".pending", "recover me");
        rejects(() => install(stage, a, true), "block unresolved interrupted transaction");
        expect(File.ReadAllText(archive + ".pending") == "recover me" && hashFile(archive) == before,
            "do not overwrite recovery evidence");
        File.Delete(archive + ".pending");
        putFile(archive + ".building", "not committed");
        expect(install(stage, a, true) == 3 && !File.Exists(archive + ".building"), "retry incomplete build");
        string s = beginStage();
        putFile(Path.Combine(s, "nested", "sample"), "stale");
        expect(beginStage() == s && !Directory.GetFileSystemEntries(s).Any(), "bounded scratch after interrupted extraction");
        endStage();
        string tag = Path.Combine(Path.GetDirectoryName(s), ".owner");
        putFile(tag, "unknown"); putFile(Path.Combine(s, "mine"), "keep me");
        rejects(() => beginStage(), "reject unowned scratch");
        expect(File.Exists(Path.Combine(s, "mine")), "unowned files untouched");
        putFile(tag, StageOwner); endStage();
        string core1 = Path.Combine(home, "MAA-v6.9.9-win-x64.zip");
        string core2 = Path.Combine(home, "MAA-v6.10.0-win-x64.zip");
        string end1 = Path.Combine(home, "MaaEnd-win-x86_64-v3.7.0-rc.1.zip");
        string end2 = Path.Combine(home, "MaaEnd-win-x86_64-v3.7.0.zip");
        string bad = Path.Combine(home, "MaaEnd-win-x86_64-v9.9.9.zip");
        string other = Path.Combine(home, "my-backup.zip");
        fakeCore(core2); fakeCore(core1); fakeEnd(end2, "v3.7.0"); fakeEnd(end1, "v3.7.0-rc.1");
        fakeEnd(bad, "v1.0.0"); putFile(other, "private");
        putFile(core2 + ".part", "stale"); putFile(other + ".part", "keep");
        expect(tidyCache() == 3 && !File.Exists(core1) && !File.Exists(end1) &&
            File.Exists(core2) && File.Exists(end2) && !File.Exists(core2 + ".part"),
            "one package per product with numeric and prerelease ordering");
        expect(tidyCache() == 0 && File.Exists(bad) && File.Exists(other) && File.Exists(other + ".part") &&
            File.Exists(Path.Combine(home, "MaaResource-main.zip")) && File.Exists(savedFile),
            "cache cleanup preserves unknown files, mismatches, offline resources and settings");
        string logFile = Path.Combine(home, "更新记录.log");
        putFile(logFile, new string('x', LogLimit));
        log("recent");
        expect(new FileInfo(logFile).Length < LogLimit && File.ReadAllText(logFile).Contains("recent"), "bounded diagnostic log");
    }
}
