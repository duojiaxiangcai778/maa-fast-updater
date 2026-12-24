using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

partial class Helper
{
    // The same normalized installation always owns exactly one committed archive.
    static string rollbackFile(string p)
    {
        string full = Path.GetFullPath(p).TrimEnd('\\').ToUpperInvariant();
        using (var h = SHA256.Create())
        {
            string key = BitConverter.ToString(h.ComputeHash(Encoding.UTF8.GetBytes(full)), 0, 16).Replace("-", "");
            return Path.Combine(home, "Backups", (isEnd(p) ? "MaaEnd-" : "MAA-") + key + ".zip");
        }
    }

    static string archiveName(string relative) { return "files/" + relative.Replace('\\', '/'); }

    static bool matchesSaved(ZipArchive zip, string rel, string dest)
    {
        var entry = zip.GetEntry(archiveName(rel));
        if (entry == null || !File.Exists(dest) || entry.Length != new FileInfo(dest).Length) return false;
        using (var sha = SHA256.Create())
        using (var copy = entry.Open())
        using (var liveFile = File.OpenRead(dest))
            return sha.ComputeHash(copy).SequenceEqual(sha.ComputeHash(liveFile));
    }

    static int install(string stage, string p, bool res)
    {
        if (isRunning(p)) throw new IOException("目标还在运行，请完全退出后重试。");
        string archive = rollbackFile(p);
        string pending = archive + ".pending", building = archive + ".building";
        guard(archive); guard(pending); guard(building);
        if (File.Exists(pending) || Directory.Exists(pending))
            throw new IOException("上次更新未完成，已保留回退文件。请先检查 " + pending);
        var changed = new List<string>();
        var existed = new HashSet<string>(PathComparer);
        bool keep = isEnd(p) || res || String.CompareOrdinal(date(p), date(stage)) <= 0;
        foreach (string f in Directory.GetFiles(stage, "*", SearchOption.AllDirectories)
                                        .OrderBy(x => x.EndsWith(marker, StringComparison.OrdinalIgnoreCase) ? 1 : 0))
        {
            string rel = f.Substring(stage.Length + 1);
            string target = safe(p, rel);
            guard(f); guard(target);
            if (!keep && resource(rel) && File.Exists(target) &&
                File.GetLastWriteTimeUtc(target) == File.GetLastWriteTimeUtc(p + marker)) continue;
            if (same(f, target)) continue;
            if (Directory.Exists(target)) throw new IOException("目标文件位置是目录：" + target);
            if (File.Exists(target)) existed.Add(rel);
            changed.Add(rel);
        }
        if (changed.Count == 0) return 0;

        Directory.CreateDirectory(Path.GetDirectoryName(archive));
        // Finish and verify the ZIP before touching the installation. Only an incomplete
        // build is disposable. A pending transaction may contain the sole recovery copy.
        if (File.Exists(building)) File.Delete(building);
        try
        {
            using (var stream = new FileStream(building, FileMode.CreateNew, FileAccess.ReadWrite, FileShare.None))
            {
                using (var z = new ZipArchive(stream, ZipArchiveMode.Create, true, Encoding.UTF8))
                {
                    var data = new { format = 1, installation = Path.GetFullPath(p),
                        createdUtc = DateTime.UtcNow.ToString("o"),
                        replaced = changed.Where(r => existed.Contains(r)).ToArray(),
                        added = changed.Where(r => !existed.Contains(r)).ToArray() };
                    var json = new JavaScriptSerializer { MaxJsonLength = 16777216 };
                    using (var w = new StreamWriter(z.CreateEntry("restore.json").Open(), new UTF8Encoding(false)))
                        w.Write(json.Serialize(data));
                    foreach (string r in changed.Where(r => existed.Contains(r)))
                        z.CreateEntryFromFile(safe(p, r), archiveName(r), CompressionLevel.Fastest);
                }
                stream.Flush(true);
            }
            using (var z = ZipFile.OpenRead(building))
                foreach (string r in existed)
                    if (!matchesSaved(z, r, safe(p, r))) throw new IOException("回退包核验失败：" + r);
            File.Move(building, pending);
        }
        finally { if (File.Exists(building)) File.Delete(building); }

        var touched = new List<string>();
        try
        {
            if (isRunning(p)) throw new IOException("安装前目标已启动，未执行写入。");
            foreach (string r in changed)
            {
                string target = safe(p, r);
                guard(target);
                if (File.Exists(target) != existed.Contains(r))
                    throw new IOException("更新期间目标变化：" + r);
                Directory.CreateDirectory(Path.GetDirectoryName(target));
                touched.Add(r);
                File.Copy(safe(stage, r), target, existed.Contains(r));
            }
            publish(pending, archive);
        }
        catch (Exception error)
        {
            bool ok = true;
            try
            {
                using (var z = ZipFile.OpenRead(pending))
                    foreach (string r in touched.AsEnumerable().Reverse())
                        try
                        {
                            string target = safe(p, r);
                            guard(target);
                            if (existed.Contains(r))
                            {
                                if (!matchesSaved(z, r, target))
                                {
                                    z.GetEntry(archiveName(r)).ExtractToFile(target, true);
                                    if (!matchesSaved(z, r, target)) ok = false;
                                }
                            }
                            else if (File.Exists(target)) File.Delete(target);
                        }
                        catch { ok = false; }
                if (ok) File.Delete(pending);
            }
            catch { ok = false; }
            throw new IOException(error.Message + (ok ? "\n已回退本次修改。" : "\n请检查回退包：" + pending), error);
        }
        log("已保留本次更新前的差异文件 " + archive);
        return changed.Count;
    }

    const string StageOwner = "MaaPcHelper staging area v1";
    static string stageLocation { get { return Path.Combine(home, "Staging", "current"); } }

    static void removeStageTree(string p)
    {
        guard(p);
        foreach (string item in Directory.GetFileSystemEntries(p))
        {
            guard(item);
            if (Directory.Exists(item)) removeStageTree(item);
            else File.Delete(item);
        }
        Directory.Delete(p);
    }

    static void clearStage()
    {
        string stage = stageLocation;
        string tag = Path.Combine(Path.GetDirectoryName(stage), ".owner");
        guard(stage); guard(tag);
        if (!Directory.Exists(stage)) return;
        if (!File.Exists(tag) || new FileInfo(tag).Length > 64 || File.ReadAllText(tag) != StageOwner)
            throw new IOException("暂存目录未标记为本助手所有，已保留：" + stage);
        removeStageTree(stage);
    }

    static string beginStage()
    {
        string stage = stageLocation;
        string parent = Path.GetDirectoryName(stage);
        string tag = Path.Combine(parent, ".owner");
        guard(stage); guard(tag);
        if (Directory.Exists(parent))
        {
            if (!File.Exists(tag) || new FileInfo(tag).Length > 64 || File.ReadAllText(tag) != StageOwner)
                throw new IOException("暂存目录归属不明，未覆盖：" + parent);
            clearStage();
        }
        else
        {
            Directory.CreateDirectory(parent);
            File.WriteAllText(tag, StageOwner);
        }
        Directory.CreateDirectory(stage);
        return stage;
    }

    static void endStage()
    {
        try { clearStage(); }
        catch (Exception ex) { log("暂存目录暂未清理：" + ex.Message); }
    }

    static readonly Regex CoreCacheName = new Regex(
        @"^MAA-v?(\d{1,5}\.\d{1,5}\.\d{1,5}(?:\.\d{1,5})?)-win-x64\.zip$", RegexOptions.CultureInvariant);
    static readonly Regex EndCacheName = new Regex(
        @"^MaaEnd-win-x86_64-v(\d{1,5}\.\d{1,5}\.\d{1,5}(?:-(?:alpha|beta|rc)\.\d{1,5})?)\.zip$", RegexOptions.CultureInvariant);

    // Limit legacy cache cleanup to recognized published packages in the helper's own folder.
    static Version cacheVersion(string file, bool end)
    {
        var match = (end ? EndCacheName : CoreCacheName).Match(Path.GetFileName(file));
        if (!match.Success) return null;
        try
        {
            guard(file);
            using (var z = ZipFile.OpenRead(file))
            {
                if (end)
                {
                    var info = z.GetEntry("interface.json");
                    if (info == null || info.Length > 4194304 || z.GetEntry("MaaEnd.exe") == null ||
                        !z.Entries.Any(e => e.FullName.StartsWith("maafw/", StringComparison.Ordinal))) return null;
                    using (var r = new StreamReader(info.Open()))
                    {
                        var fields = new JavaScriptSerializer().Deserialize<Dictionary<string,object>>(r.ReadToEnd());
                        if ((string)fields["name"] != "MaaEnd" ||
                            (string)fields["version"] != "v" + match.Groups[1].Value) return null;
                    }
                    return rank(match.Groups[1].Value);
                }
                if (z.GetEntry("MAA.exe") == null || z.GetEntry("MaaCore.dll") == null ||
                    z.GetEntry("resource/version.json") == null) return null;
                return new Version(match.Groups[1].Value);
            }
        }
        catch { return null; }
    }

    static int tidyCache()
    {
        int removed = 0;
        guard(home);
        string[] files = Directory.GetFiles(home, "*", SearchOption.TopDirectoryOnly);
        foreach (bool end in new[] { false, true })
        {
            var ordered = files.Select(f => new { FileName = f, Version = cacheVersion(f, end) })
                .Where(x => x.Version != null).OrderByDescending(x => x.Version)
                .ThenByDescending(x => File.GetLastWriteTimeUtc(x.FileName)).ToArray();
            foreach (var old in ordered.Skip(1))
                try
                {
                    guard(old.FileName);
                    File.Delete(old.FileName);
                    removed++;
                    log("已清理旧下载包 " + Path.GetFileName(old.FileName));
                }
                catch (Exception ex) { log("下次重试清理缓存：" + ex.Message); }
        }
        foreach (string f in files)
        {
            string name = Path.GetFileName(f);
            if (!name.EndsWith(".part", StringComparison.Ordinal)) continue;
            string full = name.Substring(0, name.Length - 5);
            if (!CoreCacheName.IsMatch(full) && !EndCacheName.IsMatch(full) && full != "MaaResource-main.zip") continue;
            try { guard(f); File.Delete(f); removed++; }
            catch (Exception ex) { log("下次重试清理未完成的下载：" + ex.Message); }
        }
        return removed;
    }

    static void maintainStorage()
    {
        endStage();
        try { tidyCache(); }
        catch (Exception ex) { log("缓存清理未完成：" + ex.Message); }
    }

    static readonly object LogLock = new object();
    const int LogLimit = 1024 * 1024;
    static void log(string message)
    {
        try
        {
            lock (LogLock)
            {
                string path = Path.Combine(home, "更新记录.log");
                guard(path);
                string line = DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " +
                    (message.Length > 16384 ? message.Substring(0, 16384) : message) + Environment.NewLine;
                if (File.Exists(path) && new FileInfo(path).Length + Encoding.UTF8.GetByteCount(line) > LogLimit)
                    File.WriteAllText(path, line, new UTF8Encoding(false));
                else File.AppendAllText(path, line, new UTF8Encoding(false));
            }
        }
        catch { }
    }
}
