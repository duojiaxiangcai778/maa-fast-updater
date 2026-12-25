package com.jinjin.maafast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 下载器：借鉴 Ghost-Downloader-3（XiaoYouChR/Ghost-Downloader-3，GPL-3.0）的 GitHub 加速思路——
 * 1) 候选站点并发探测，按实测速率选线；
 * 2) 大文件按 Range 分块直写目标文件（写完即完整文件，不需要事后合并）；
 * 3) 任一块失败就换下一条线路重试，已完成的块不重下；
 * 4) 单流下载时监测速率，早期掉速就换线。
 */
public class Downloader {

    public interface Listener {
        default void onRoute(String message) { }
        /** 在下载线程回调，UI 需要自己 post 到主线程。 */
        void onProgress(long done, long total, double bytesPerSec, String prefix);

        void onRetry(String prefix, String reason);
    }

    public static class Result {
        public final File file;
        public final String prefix;

        Result(File file, String prefix) {
            this.file = file;
            this.prefix = prefix;
        }
    }

    /** 单流时：已下到这么多就不再中途换线（避免反复重下） */
    private static final long COMMIT_BYTES = 6L * 1024 * 1024;
    /** 换线判据：窗口内至少这么多字节 + 这么久，且低于门槛带宽 */
    private static final long GUARD_MIN_BYTES = 1200L * 1024;
    private static final long GUARD_WINDOW_MS = 5000L;
    private static final double GUARD_MIN_BPS = 900 * 1024;

    /** 分块参数 */
    private static final long MIN_CHUNK = 2L * 1024 * 1024;
    private static final long MAX_CHUNK = 8L * 1024 * 1024;
    private static final int PARALLEL = 8;
    private static final long PARALLEL_MIN_SIZE = 16L * 1024 * 1024;

    // ------------------------------------------------------------ 单流

    public static Result download(String rawUrl, File dest, String accel, Listener listener) throws Exception {
        return downloadFast(rawUrl, dest, accel, 0, listener);
    }

    private static Result single(String rawUrl, File dest, List<Net.Route> routes, long expected, Listener listener) throws Exception {
        File part = new File(dest.getAbsolutePath() + ".part");
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        if (part.exists() && !part.delete()) throw new IOException("无法重置临时文件");
        Exception last = null;
        for (Net.Route route : routes) {
            try {
                fetch(rawUrl, part, listener, route.prefix, expected);
                if (dest.exists()) dest.delete();
                if (!part.renameTo(dest)) throw new Exception("无法重命名下载文件");
                return new Result(dest, route.prefix);
            } catch (Exception e) {
                last = e;
                if (listener != null) {
                    listener.onRetry(route.prefix,
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
            }
        }
        throw last == null ? new Exception("下载失败") : last;
    }

    private static void fetch(String url, File part, Listener listener, String prefix, long expected) throws Exception {
        long have = part.exists() ? part.length() : 0L;
        HttpURLConnection conn = Net.connection(prefix, url);
        conn.setRequestProperty("Accept-Encoding", "identity");
        if (have > 0) conn.setRequestProperty("Range", "bytes=" + have + "-");
        int code = conn.getResponseCode();
        if (code == 200) {
            have = 0;
            if (part.exists() && !part.delete()) throw new Exception("无法重置临时文件");
        } else if (code != 206 || conn.getHeaderField("Content-Range") == null ||
                !conn.getHeaderField("Content-Range").startsWith("bytes " + have + "-")) {
            conn.disconnect();
            throw new Exception("HTTP " + code);
        }
        long contentLen = conn.getContentLengthLong();
        long total = contentLen > 0 ? have + contentLen : -1;

        long start = System.currentTimeMillis();
        long startBytes = have;
        long lastReport = 0;
        long guardStart = start;
        long guardBytes = have;
        boolean committed = have >= COMMIT_BYTES;
        InputStream in = conn.getInputStream();
        FileOutputStream out = new FileOutputStream(part, have > 0);
        try {
            byte[] buf = new byte[128 * 1024];
            int n;
            long done = have;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (now - lastReport >= 200) {
                    lastReport = now;
                    double secs = Math.max(0.001, (now - start) / 1000.0);
                    if (listener != null) listener.onProgress(done, total, (done - startBytes) / secs, prefix);
                }
                if (!committed && done - guardBytes >= GUARD_MIN_BYTES && now - guardStart >= GUARD_WINDOW_MS) {
                    double winSpeed = (done - guardBytes) * 1000.0 / (now - guardStart);
                    if (winSpeed < GUARD_MIN_BPS) {
                        throw new IOException("线路太慢 " + Math.round(winSpeed / 1024) + " KB/s，换线");
                    }
                    committed = true;
                }
                if (!committed && now - guardStart >= GUARD_WINDOW_MS * 2) committed = true;
            }
            if (listener != null) listener.onProgress(done, total, 0, prefix);
        } finally {
            try {
                out.flush();
                out.getFD().sync();
            } catch (Exception ignored) {
            }
            try {
                out.close();
            } catch (Exception ignored) {
            }
            try {
                in.close();
            } catch (Exception ignored) {
            }
            conn.disconnect();
        }
        if (total > 0 && part.length() != total) {
            throw new Exception("长度不符 " + part.length() + "/" + total);
        }
        if (expected > 0 && part.length() != expected) {
            part.delete();
            throw new IOException("安装包长度不符");
        }
        try (java.util.zip.ZipFile archive = new java.util.zip.ZipFile(part)) {
            if (archive.size() == 0) throw new IOException("空压缩包");
        } catch (IOException invalid) { part.delete(); throw invalid; }
    }

    // ------------------------------------------------------------ 分块直写

    /** 大包：支持 206 的线路开 8 路分块直写；一条都不支持就退回单流 */
    public static Result downloadFast(String rawUrl, File dest, String accel,
                                      long expectSize, Listener listener) throws Exception {
        if (listener != null) listener.onRoute("正在并发测速，选择最快线路…");
        List<Net.Route> routes = Net.measure(rawUrl, Net.prefixes(accel), expectSize);
        Net.Route best = routes.get(0);
        if (expectSize == 0 && rawUrl.endsWith(".apk") && best.totalBytes > 0
                && best.totalBytes <= 1500000000L) expectSize = best.totalBytes;
        if (listener != null) listener.onRoute(best.speed > 0 ?
                String.format(java.util.Locale.US, "选用 %s · %.2f MB/s", Net.label(best.prefix), best.speed / 1048576.0)
                : "测速超时，回退官方连接");
        if (expectSize >= PARALLEL_MIN_SIZE && best.range) {
            List<Net.Route> ranges = new ArrayList<>();
            for (Net.Route r : routes) if (r.range) ranges.add(r);
            try { return chunked(rawUrl, ranges, dest, expectSize, listener); }
            catch (Exception e) {
                if (dest.exists()) dest.delete();
                if (listener != null) listener.onRetry(best.prefix, "分片失败，改用整包");
                if (routes.size() > 1) routes.add(routes.remove(0));
            }
        }
        return single(rawUrl, dest, routes, expectSize, listener);
    }

    private static Result chunked(String rawUrl, List<Net.Route> rangeRoutes, File dest,
                                  long size, final Listener listener) throws Exception {
        final long chunk = Math.max(MIN_CHUNK, Math.min(MAX_CHUNK, size / (PARALLEL * 4)));
        final int chunks = (int) ((size + chunk - 1) / chunk);
        final AtomicInteger next = new AtomicInteger(0);
        final AtomicLong done = new AtomicLong(0);
        final Exception[] failure = new Exception[1];
        final String[] usedPrefix = {rangeRoutes.get(0).prefix};
        final long t0 = System.currentTimeMillis();
        final long[] lastReport = {0L};

        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        if (dest.exists()) dest.delete();

        AtomicInteger preferred = new AtomicInteger();
        Thread[] workers = new Thread[PARALLEL];
        for (int i = 0; i < PARALLEL; i++) {

            workers[i] = new Thread(() -> {
                RandomAccessFile raf = null;
                try {
                    raf = new RandomAccessFile(dest, "rw");
                    while (true) {
                        synchronized (failure) {
                            if (failure[0] != null) return;
                        }
                        int idx = next.getAndIncrement();
                        if (idx >= chunks) return;
                        long start = idx * chunk;
                        long end = Math.min(size - 1, start + chunk - 1);
                        downloadChunk(raf, rawUrl, rangeRoutes, start, end, preferred,
                                done, size, listener, lastReport, t0, usedPrefix);
                    }
                } catch (Exception e) {
                    synchronized (failure) {
                        if (failure[0] == null) failure[0] = e;
                    }
                } finally {
                    try {
                        if (raf != null) raf.close();
                    } catch (Exception ignored) {
                    }
                }
            });
            workers[i].start();
        }
        for (Thread t : workers) t.join();
        if (failure[0] != null) throw failure[0];
        if (dest.length() != size) throw new Exception("长度不符 " + dest.length() + "/" + size);
        if (listener != null) listener.onProgress(size, size, 0, usedPrefix[0]);
        return new Result(dest, usedPrefix[0]);
    }

    private static void downloadChunk(RandomAccessFile raf, String rawUrl, List<Net.Route> rangeRoutes,
                                      long start, long end, AtomicInteger preferred, AtomicLong done, long size,
                                      Listener listener, long[] lastReport, long t0, String[] usedPrefix)
            throws Exception {
        final long want = end - start + 1;
        Exception last = null;
        int workerSeed = preferred.get();
        for (int k = 0; k < rangeRoutes.size(); k++) {
            Net.Route route = rangeRoutes.get((workerSeed + k) % rangeRoutes.size());
            HttpURLConnection conn = null;
            long got = 0;
            try {
                conn = Net.connection(route.prefix, rawUrl);
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
                int code = conn.getResponseCode();
                if (code != 206 || !("bytes " + start + "-" + end + "/" + size).equals(conn.getHeaderField("Content-Range")))
                    throw new IOException("分段范围不符 HTTP " + code);
                InputStream in = conn.getInputStream();
                byte[] buf = new byte[128 * 1024];
                raf.seek(start);
                int r;
                while (got < want && (r = in.read(buf, 0, (int)Math.min(buf.length, want - got))) > 0) {
                    raf.write(buf, 0, r);
                    got += r;
                    long sum = done.addAndGet(r);
                    long now = System.currentTimeMillis();
                    if (now - lastReport[0] >= 250) {
                        lastReport[0] = now;
                        if (listener != null) {
                            double secs = Math.max(0.001, (now - t0) / 1000.0);
                            listener.onProgress(sum, size, sum / secs, usedPrefix[0]);
                        }
                    }
                }
                in.close();
                if (got != want) throw new IOException("分片长度不符 " + got + "/" + want);
                if (k > 0 && workerSeed + k < rangeRoutes.size()) preferred.compareAndSet(workerSeed, workerSeed + k);
                usedPrefix[0] = rangeRoutes.get(preferred.get()).prefix;
                if (listener != null) {
                    long now = System.currentTimeMillis();
                    double secs = Math.max(0.001, (now - t0) / 1000.0);
                    listener.onProgress(done.get(), size, done.get() / secs, route.prefix);
                }
                return;
            } catch (Exception e) {
                last = e;
                if (got > 0) done.addAndGet(-got);
                if (listener != null && k < rangeRoutes.size() - 1) {
                    listener.onRetry(route.prefix, e.getMessage() == null ? "分片失败" : e.getMessage());
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw last == null ? new Exception("分片下载失败") : last;
    }
}
