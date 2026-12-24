package com.jinjin.maafast;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * MAA（MaaMeow 0.30+）资源更新：
 *
 * 资源 = APK 内 assets/maa_base.pak（基线）+ 应用私有目录 files/maa/ro/maa_overlay.pak（增量层）。
 * 官方资源仓库 MaaResource 的 main.zip 下来后，只把与基线「不同」的文件打成 MAAPAK v1 delta 包放进 overlay，
 * 版本戳取自 zip 内 resource/version.json 的 last_updated —— 与 App 自身更新逻辑一致，MAA 才会认为资源最新。
 */
public final class ResourceUpdater {

    public static final String ZIP_URL =
            "https://github.com/MaaAssistantArknights/MaaResource/archive/refs/heads/main.zip";

    private static final String ZIP_TOP = "MaaResource-main/";
    private static final String ZIP_SUB = "resource/";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    public interface Listener {
        void onStage(String text);

        void onProgress(int permille);
    }

    public static class Status {
        public String baseVersion = "";
        public String overlayVersion = "";
        public String current = "";
        public boolean rootOk;
        public long overlayBytes;
    }

    public static class Result {
        public String version;
        public int written;
        public int skipped;
        public long packBytes;
        public String note = "";
    }

    private ResourceUpdater() {
    }

    public static String overlayPath(String pkg) {
        return "/data/data/" + pkg + "/files/maa/ro/" + PackFormat.OVERLAY_PACK_FILE_NAME;
    }

    // ---------------------------------------------------------------- 探测

    /** 读内置基线版本（APK 内 assets/maa_base.pak） */
    public static String baseVersion(Context ctx, String pkg) throws Exception {
        String apk = apkPath(ctx, pkg);
        ZipFile zf = new ZipFile(apk);
        try {
            ZipEntry e = zf.getEntry("assets/" + PackFormat.BASE_PACK_FILE_NAME);
            if (e == null) return "";
            InputStream in = zf.getInputStream(e);
            try {
                return PackIndexReader.readVersion(in);
            } finally {
                in.close();
            }
        } finally {
            zf.close();
        }
    }

    static String apkPath(Context ctx, String pkg) throws PackageManager.NameNotFoundException {
        PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, 0);
        return pi.applicationInfo.sourceDir;
    }

    /** 把现有 overlay 拷到可读位置（需 root），没有则返回 null */
    public static File pullOverlay(String pkg, File workDir) {
        File dest = new File(workDir, "prev_overlay.pak");
        if (dest.exists()) dest.delete();
        String target = overlayPath(pkg);
        // 必须走 init 的挂载命名空间：App 内 su 会话看到的 /data/data 是被遮蔽的视图
        RootInstaller.execRoot(rootNs("cp -f '" + target + "' '" + dest.getAbsolutePath() + "' && chmod 644 '"
                + dest.getAbsolutePath() + "' 2>/dev/null"));
        if (!dest.exists() || dest.length() < PackFormat.HEADER_SIZE) {
            if (dest.exists()) dest.delete();
            return null;
        }
        return dest;
    }

    /** 用 init 挂载命名空间执行（Toybox nsenter 需要 -- 分隔命令） */
    static String rootNs(String cmd) {
        return "nsenter -t 1 -m -- sh -c '" + cmd.replace("'", "'\\''") + "'";
    }

    static synchronized void cleanIdle(File workDir) {
        UpdateCache.cleanResources(workDir, null);
    }

    public static synchronized Status probe(Context ctx, String pkg, File workDir) {
        try { return probeLocked(ctx, pkg, workDir); }
        finally { UpdateCache.cleanResources(workDir, null); }
    }

    private static Status probeLocked(Context ctx, String pkg, File workDir) {
        Status s = new Status();
        s.rootOk = RootInstaller.available();
        try {
            s.baseVersion = baseVersion(ctx, pkg);
        } catch (Exception ignored) {
        }
        if (s.rootOk) {
            File prev = pullOverlay(pkg, workDir);
            if (prev != null) {
                s.overlayBytes = prev.length();
                try {
                    s.overlayVersion = PackIndexReader.read(prev).version;
                } catch (Exception ignored) {
                }
            }
        }
        s.current = newer(s.baseVersion, s.overlayVersion);
        return s;
    }

    private static String newer(String a, String b) {
        if (a == null || a.isEmpty()) return b == null ? "" : b;
        if (b == null || b.isEmpty()) return a;
        return PackFormat.compareVersion(a, b) >= 0 ? a : b;
    }

    // ---------------------------------------------------------------- 应用

    /**
     * 下载 → 差分打包 → root 写入 overlay。
     *
     * @param zipOverride 可传入已下载好的 zip（null 则按加速前缀现下）
     */
    public static synchronized Result apply(Context ctx, String pkg, String accel, File workDir,
                               File zipOverride, Listener l, Downloader.Listener dl) throws Exception {
        try { return applyLocked(ctx, pkg, accel, workDir, zipOverride, l, dl); }
        finally { UpdateCache.cleanResources(workDir, zipOverride); }
    }

    private static Result applyLocked(Context ctx, String pkg, String accel, File workDir,
                               File zipOverride, Listener l, Downloader.Listener dl) throws Exception {
        if (!RootInstaller.available()) {
            throw new Exception("资源更新需要 root：overlay 包必须写进 MAA 的应用私有目录");
        }
        String baseVer = baseVersion(ctx, pkg);
        File prev = pullOverlay(pkg, workDir);
        String prevVer = "";
        PackIndexReader.Info prevInfo = null;
        if (prev != null) {
            try {
                prevInfo = PackIndexReader.read(prev);
                prevVer = prevInfo.version;
            } catch (IOException ignored) {
                prevInfo = null;
            }
        }
        String current = newer(baseVer, prevVer);
        final long t0 = System.currentTimeMillis();
        log(ctx, "apply start current=" + current);

        File zip = zipOverride;
        if (zip == null) {
            // 先花几百字节问一次线上版本，已最新就别白下 14 MB
            stage(l, "检查资源版本…", 20);
            try {
                String probeVer = Net.fetchResourceVersion(accel);
                if (!current.isEmpty() && PackFormat.compareVersion(probeVer, current) <= 0) {
                    Result r = new Result();
                    r.version = current;
                    r.note = "资源已是最新（" + current + "）";
                    stage(l, r.note, 1000);
                    return r;
                }
            } catch (Exception ignored) {
            }
            stage(l, "下载资源包…", 40);
            File dest = new File(workDir, "MaaResource-main.zip");
            if (dest.exists()) dest.delete();
            zip = Downloader.download(ZIP_URL, dest, accel, dl).file;
            log(ctx, "zip " + zip.length() + "B in " + (System.currentTimeMillis() - t0) + "ms");
        }

        stage(l, "检查版本…", 120);
        String remoteVer = readRemoteVersion(zip);
        if (remoteVer == null || remoteVer.isEmpty()) throw new Exception("资源包里没有 version.json");
        if (!current.isEmpty() && PackFormat.compareVersion(remoteVer, current) <= 0) {
            Result r = new Result();
            r.version = current;
            r.note = "已是最新（" + current + "）";
            stage(l, r.note, 1000);
            return r;
        }

        stage(l, "读取内置基线索引…", 160);
        PackIndexReader.Info baseInfo = readBaseIndex(ctx, pkg);
        log(ctx, "base index in " + (System.currentTimeMillis() - t0) + "ms entries=" + (baseInfo == null ? -1 : baseInfo.entries.size()));

        stage(l, "比对变更…", 200);
        List<PackWriter.EntrySrc> items = new ArrayList<>();
        Set<String> inZip = new HashSet<>();
        CRC32 crc = new CRC32();
        int skipped = 0;
        ZipFile zf = new ZipFile(zip);
        try {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                if (ze.isDirectory()) continue;
                String rel = relPath(ze.getName());
                if (rel == null) continue;
                boolean isVersion = rel.equals(PackFormat.VERSION_FILE);
                inZip.add(rel);
                long size = ze.getSize();
                long zcrc = ze.getCrc();
                if (!isVersion && size >= 0 && zcrc >= 0 && baseInfo != null) {
                    PackIndexReader.EntryMeta bm = baseInfo.entries.get(rel);
                    if (bm != null && bm.rawSize == size && (bm.crc32 & 0xFFFFFFFFL) == zcrc) {
                        skipped++;
                        continue;
                    }
                }
                byte[] raw = readAll(zf.getInputStream(ze));
                crc.reset();
                crc.update(raw);
                items.add(new PackWriter.EntrySrc(rel, raw, (int) crc.getValue(), 6));
            }
        } finally {
            zf.close();
        }

        // 旧 overlay 里 zip 已不再提供的条目继续保留（与 WpfGui 的覆盖合并语义一致）
        int carried = 0;
        if (prevInfo != null && prev != null && !prevInfo.entries.isEmpty()) {
            RandomAccessFile raf = new RandomAccessFile(prev, "r");
            try {
                for (java.util.Map.Entry<String, PackIndexReader.EntryMeta> e : prevInfo.entries.entrySet()) {
                    String rel = e.getKey();
                    if (inZip.contains(rel) || rel.equals(PackFormat.VERSION_FILE)) continue;
                    byte[] raw = readEntry(raf, e.getValue());
                    if (raw == null) continue;
                    crc.reset();
                    crc.update(raw);
                    items.add(new PackWriter.EntrySrc(rel, raw, (int) crc.getValue(), 6));
                    carried++;
                }
            } finally {
                raf.close();
            }
        }

        stage(l, "打包增量（" + items.size() + " 项）…", 500);
        File out = new File(workDir, PackFormat.OVERLAY_PACK_FILE_NAME);
        if (out.exists()) out.delete();
        PackWriter.build(out, true, remoteVer, items);
        log(ctx, "pack done " + out.length() + "B in " + (System.currentTimeMillis() - t0) + "ms");

        stage(l, "写入 MAA 私有目录…", 820);
        log(ctx, "install start: pkg=" + pkg + " src=" + out.length() + "B v=" + remoteVer);
        install(pkg, out, workDir);
        log(ctx, "install done: " + pkg);

        // 复核：写进去的版本戳必须等于远程版本
        File check = pullOverlay(pkg, workDir);
        String got = check == null ? "" : PackIndexReader.read(check).version;
        log(ctx, "verify: got=" + (got.isEmpty() ? "<none>" : got) + " want=" + remoteVer);
        if (!remoteVer.equals(got)) {
            throw new Exception("写入校验失败：期望 " + remoteVer + "，实际 " + (got.isEmpty() ? "空" : got));
        }

        stage(l, "重启 MAA 以加载新资源…", 940);
        RootInstaller.execRoot("am force-stop " + pkg);

        Result r = new Result();
        r.version = remoteVer;
        r.written = items.size();
        r.skipped = skipped;
        r.packBytes = out.length();
        r.note = "资源已更新到 " + remoteVer + "（" + human(out.length()) + "，跳过 "
                + skipped + " 个未变文件" + (carried > 0 ? "，沿用旧增量 " + carried + " 项" : "") + "）";
        stage(l, r.note, 1000);
        return r;
    }

    private static void install(String pkg, File pak, File workDir) throws Exception {
        String target = overlayPath(pkg);
        String dir = target.substring(0, target.lastIndexOf('/'));
        long want = pak.length();
        // 先落到 /data/local/tmp（该路径两个命名空间共享），再进 init 命名空间落位
        String remote = "/data/local/tmp/maafast_overlay.pak";
        String out = RootInstaller.execRoot(
                "cp -f '" + pak.getAbsolutePath() + "' '" + remote + "' && chmod 644 '" + remote + "'"
                        + " && " + rootNs("mkdir -p '" + dir + "' && cp -f '" + remote + "' '" + target
                        + "' && chmod 644 '" + target + "' && restorecon -F '" + target + "' 2>/dev/null"
                        + " ; stat -c 'OK %s' '" + target + "' 2>&1")
                        + "; rm -f '" + remote + "'");
        // 只认 stat 成功且大小一致；ls 的报错文本里也含文件名，不能拿来判断
        if (out == null || !out.contains("OK " + want)) {
            throw new Exception("写入失败：" + (out == null ? "su 不可用" : out.trim()));
        }
    }

    static String readRemoteVersion(File zip) throws IOException {
        ZipFile zf = new ZipFile(zip);
        try {
            ZipEntry e = zf.getEntry(ZIP_TOP + ZIP_SUB + PackFormat.VERSION_FILE);
            if (e == null) return null;
            String json = new String(readAll(zf.getInputStream(e)), UTF8);
            return PackFormat.readLastUpdated(json);
        } finally {
            zf.close();
        }
    }

    static PackIndexReader.Info readBaseIndex(Context ctx, String pkg) {
        try {
            ZipFile zf = new ZipFile(apkPath(ctx, pkg));
            try {
                ZipEntry e = zf.getEntry("assets/" + PackFormat.BASE_PACK_FILE_NAME);
                if (e == null) return null;
                InputStream in = zf.getInputStream(e);
                try {
                    return PackIndexReader.read(in);
                } finally {
                    in.close();
                }
            } finally {
                zf.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** MaaResource-main/resource/xxx → xxx */
    static String relPath(String entryName) {
        String clean = entryName.replace('\\', '/');
        if (!clean.startsWith(ZIP_TOP)) return null;
        String stripped = clean.substring(ZIP_TOP.length());
        if (!stripped.startsWith(ZIP_SUB)) return null;
        String rel = stripped.substring(ZIP_SUB.length());
        while (rel.startsWith("/")) rel = rel.substring(1);
        if (rel.isEmpty() || rel.contains("..")) return null;
        if (rel.equals(".gitignore")) return null;
        return rel;
    }

    static byte[] readEntry(RandomAccessFile raf, PackIndexReader.EntryMeta m) throws IOException {
        if (m.compSize <= 0 || m.rawSize <= 0) return new byte[0];
        byte[] comp = new byte[m.compSize];
        raf.seek(m.dataOffset);
        raf.readFully(comp);
        if (m.codec == PackFormat.CODEC_DEFLATE) return inflate(comp, (int) m.rawSize);
        return comp;
    }

    static byte[] inflate(byte[] comp, int rawSize) throws IOException {
        Inflater inf = new Inflater(true);
        try {
            inf.setInput(comp);
            byte[] out = new byte[rawSize];
            int n = 0;
            while (n < out.length && !inf.finished()) {
                int r;
                try {
                    r = inf.inflate(out, n, out.length - n);
                } catch (java.util.zip.DataFormatException e) {
                    throw new IOException("解压失败：" + e.getMessage());
                }
                if (r == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break;
                }
                n += r;
            }
            if (n != out.length) throw new IOException("解压长度不符");
            return out;
        } finally {
            inf.end();
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb);
        return String.format(Locale.US, "%.1f MB", kb / 1024.0);
    }

    private static void stage(Listener l, String text, int permille) {
        if (l == null) return;
        l.onStage(text);
        l.onProgress(permille);
    }

    /** 轻量留痕：cacheDir/resource_update.log，排查写入是否真的落地 */
    static void log(Context ctx, String msg) {
        try {
            String ts = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
                    .format(new java.util.Date());
            UpdateCache.append(ctx.getCacheDir(), ts + " " + msg);
        } catch (Exception ignored) {
        }
    }
}
