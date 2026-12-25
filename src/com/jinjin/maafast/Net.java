package com.jinjin.maafast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.*;

/** GitHub 查询 + 下载地址拼接。 */
public class Net {

    /** 默认候选；下载前同时采样，以实际吞吐排序 */
    public static final String[] FALLBACK_ACCEL = {
            "https://gh-proxy.org/",
            "https://ghfast.top/",
            "https://gh-proxy.com/",
            "https://gh.chjina.com/",
            "https://fastgit.cc/",
            "https://ghproxy.monkeyray.net/",
            "https://github.ednovas.xyz/",
            "https://ghfile.geekertao.top/",
            "https://gh.monlor.com/",
            "https://gh.nxnow.top/",
            "https://wget.la/"
    };

    /** 探测结果：线路 + 该线路是否支持 206 分片 */
    public static final class Route {
        public final String prefix;
        public final boolean range;
        /** 采样吞吐（B/s），0 表示没测到 */
        public double speed;
        long totalBytes;

        Route(String prefix, boolean range) {
            this.prefix = prefix;
            this.range = range;
        }
    }

    static final String SYSTEM = "@system";

    static boolean hasProxy(String url) {
        try {
            for (java.net.Proxy p : java.net.ProxySelector.getDefault().select(new java.net.URI(url)))
                if (p.type() != java.net.Proxy.Type.DIRECT) return true;
        } catch (Exception ignored) { }
        return false;
    }

    static String label(String prefix) {
        if (SYSTEM.equals(prefix)) return "系统代理";
        if (prefix.isEmpty()) return "官方直连";
        try { return new URL(prefix).getHost(); } catch (Exception e) { return "加速站"; }
    }

    static HttpURLConnection connection(String prefix, String raw) throws Exception {
        if (SYSTEM.equals(prefix)) return open(raw);
        URL url = new URL(join(prefix, raw));
        if (!"https".equalsIgnoreCase(url.getProtocol())) throw new java.io.IOException("需要 HTTPS");
        return configure((HttpURLConnection) url.openConnection(java.net.Proxy.NO_PROXY));
    }

    // One sample per route. A shared deadline prevents a slow endpoint from holding up the rest.
    static List<Route> measure(String raw, List<String> prefixes, long expected) throws Exception {
        List<String> all = new ArrayList<>(prefixes);
        if (hasProxy(raw)) all.add(0, SYSTEM);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(all.size());
        List<java.util.concurrent.Callable<Route>> jobs = new ArrayList<>();
        for (String prefix : all) jobs.add(() -> sample(raw, prefix, expected));
        List<Route> result = new ArrayList<>();
        try {
            for (java.util.concurrent.Future<Route> f : pool.invokeAll(jobs, 4500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (!f.isCancelled()) try {
                    Route route = f.get();
                    if (route != null) result.add(route);
                } catch (java.util.concurrent.ExecutionException ignored) { }
            }
        } finally { pool.shutdownNow(); }
        result.sort((a,b) -> Double.compare(b.speed, a.speed));
        if (result.isEmpty()) {
            if (all.contains(SYSTEM)) result.add(new Route(SYSTEM, false));
            result.add(new Route("", false));
        }
        return result;
    }

    private static Route sample(String raw, String prefix, long expected) throws Exception {
        long start = System.nanoTime();
        int limit = (int)Math.min(524288L, expected > 0 ? expected : 524288L);
        HttpURLConnection conn = connection(prefix, raw);
        try {
            conn.setConnectTimeout(3200);
            conn.setReadTimeout(2000);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Range", "bytes=0-" + (limit - 1));
            int code = conn.getResponseCode();
            if (!"https".equalsIgnoreCase(conn.getURL().getProtocol())) return null;
            long measured = 0;
            if (code == 206) {
                String h = conn.getHeaderField("Content-Range");
                if (h == null) return null;
                long total = Long.parseLong(h.substring(h.lastIndexOf('/') + 1));
                measured = total;
                if (total <= 0 || (expected > 0 && total != expected)) return null;
                limit = (int)Math.min(limit, total);
                if (!h.equals("bytes 0-" + (limit - 1) + "/" + total)) return null;
            } else if (code != 200 || (expected > 0 && conn.getContentLengthLong() > 0 &&
                    conn.getContentLengthLong() != expected)) return null;
            try (InputStream in = conn.getInputStream()) {
                byte[] b = new byte[32768];
                int got = 0;
                while (got < limit && !Thread.currentThread().isInterrupted()) {
                    int n = in.read(b, 0, Math.min(b.length, limit - got));
                    if (n <= 0) break;
                    for (int i = 0; i < n && got + i < 4; i++)
                        if (b[i] != "PK\003\004".charAt(got + i)) return null;
                    got += n;
                    if (got >= 32768 && System.nanoTime() - start >= 1800000000L) break;
                }
                if (got < Math.min(32768, limit)) return null;
                Route r = new Route(prefix, code == 206);
                r.totalBytes = measured;
                r.speed = got * 1e9 / Math.max(1L, System.nanoTime() - start);
                return r;
            }
        } finally { conn.disconnect(); }
    }

    private static final int CONNECT_TIMEOUT = 15000;
    private static final int READ_TIMEOUT = 25000;

    /** 把加速前缀列表整理成候选（含空串直连兜底，去重保序）。 */
    public static List<String> prefixes(String accel) {
        List<String> out = new ArrayList<>();
        if (accel != null) {
            for (String raw : accel.split("[\\s,;]+")) {
                String p = raw.trim();
                if (p.isEmpty()) continue;
                if (!p.startsWith("http")) p = "https://" + p;
                if (!p.endsWith("/")) p = p + "/";
                if (out.size() < 8 && p.startsWith("https://") && !out.contains(p)) out.add(p);
            }
        }
        for (String p : FALLBACK_ACCEL) {
            if (out.size() < 8 && p.startsWith("https://") && !out.contains(p)) out.add(p);
        }
        if (!out.contains("")) out.add("");
        return out;
    }

    public static String join(String prefix, String url) {
        return prefix.isEmpty() ? url : prefix + url;
    }

    /** Race independent official sources when the API stalls or rejects a request. */
    public static Release fetchLatest(Target target, String accel) throws Exception {
        String api = "https://api.github.com/repos/" + target.repo + "/releases/latest";
        boolean proxy = hasProxy(api);
        ExecutorService workers = Executors.newFixedThreadPool(proxy ? 4 : 2);
        CompletionService<Release> done = new ExecutorCompletionService<>(workers);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        boolean limited = false;
        Release missing = null;
        try {
            done.submit(() -> fromApi(target, api, SYSTEM));
            Future<Release> first = done.poll(1200, TimeUnit.MILLISECONDS);
            if (first != null) {
                try {
                    Release r = first.get();
                    if (r.hasAsset) return r;
                    missing = r;
                } catch (ExecutionException e) { limited = e.getCause() instanceof RateLimit; }
            }
            done.submit(() -> fromPage(target, SYSTEM));
            if (proxy) {
                done.submit(() -> fromApi(target, api, ""));
                done.submit(() -> fromPage(target, ""));
            }
            for (int n = (first == null ? 1 : 0) + (proxy ? 3 : 1); n > 0; n--) {
                Future<Release> f = done.poll(deadline-System.nanoTime(), TimeUnit.NANOSECONDS);
                if (f == null) break;
                try {
                    Release r = f.get();
                    if (r.hasAsset) return r;
                    missing = r;
                } catch (ExecutionException e) { limited |= e.getCause() instanceof RateLimit; }
            }
            if (missing != null) return missing;
            throw new java.io.IOException(limited ? "GitHub 暂时限流，官方发布页也未能确认版本，请稍后重试"
                    : "GitHub 接口和官方发布页均未能确认版本，请检查网络后重试");
        } finally { workers.shutdownNow(); }
    }

    private static final class RateLimit extends java.io.IOException {}

    private static HttpURLConnection query(String prefix, String url) throws Exception {
        HttpURLConnection c = connection(prefix, url);
        c.setConnectTimeout(4500);
        c.setReadTimeout(5500);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Accept-Encoding", "identity");
        return c;
    }

    private static String payload(HttpURLConnection c) throws Exception {
        int status = c.getResponseCode();
        if (status == 403 || status == 429) throw new RateLimit();
        if (status != 200) throw new java.io.IOException("HTTP " + status);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (Thread.currentThread().isInterrupted() || bytes.size()+n > 4194304)
                    throw new java.io.IOException("版本查询已停止");
                bytes.write(buf,0,n);
            }
            return bytes.toString("UTF-8");
        }
    }

    private static Release fromApi(Target target, String api, String prefix) throws Exception {
        HttpURLConnection c = query(prefix, api);
        try {
            c.setRequestProperty("Accept", "application/vnd.github+json");
            return parse(payload(c), target);
        } finally { c.disconnect(); }
    }

    static Release fromPage(Target target, String prefix) throws Exception {
        String base = "https://github.com/" + target.repo + "/releases/";
        HttpURLConnection c = query(prefix, base+"latest");
        String tag;
        try {
            int status = c.getResponseCode();
            if (status != 302 && status != 301 && status != 307 && status != 308)
                throw new java.io.IOException("发布页未返回正式版本");
            String location = new URL(c.getURL(), c.getHeaderField("Location")).toString();
            if (!location.startsWith(base+"tag/")) throw new java.io.IOException("发布地址异常");
            tag = location.substring((base+"tag/").length());
            checkTag(tag);
        } finally { c.disconnect(); }
        c = query(prefix, base+"expanded_assets/"+tag);
        try { return pageAsset(target, tag, payload(c)); }
        finally { c.disconnect(); }
    }

    private static void checkTag(String tag) throws java.io.IOException {
        if (!tag.matches("[vV]?[0-9][A-Za-z0-9.+-]{0,63}")) throw new java.io.IOException("发布版本异常");
    }

    static Release pageAsset(Target target, String tag, String html) throws Exception {
        checkTag(tag);
        String path = "/" + target.repo + "/releases/download/" + tag + "/";
        Matcher links = Pattern.compile("href=\"" + Pattern.quote(path) + "([A-Za-z0-9_.+-]+\\.apk)\"").matcher(html);
        while (links.find()) {
            String name = links.group(1);
            if (!target.matchAsset(name) || !UpdateCache.matches(target.kind,name)) continue;
            int end = html.indexOf("</li>", links.end());
            if (end < 0) break;
            String row = html.substring(links.end(),end);
            if (row.contains("<li") || row.contains("/releases/download/")) continue;
            Matcher sha = Pattern.compile("sha256:[0-9a-fA-F]{64}\\b").matcher(row);
            if (!sha.find()) continue;
            String digest = sha.group();
            while (sha.find()) if (!digest.equalsIgnoreCase(sha.group()))
                throw new java.io.IOException("官方摘要冲突");
            Release r = new Release(tag, Release.normalize(tag), name, 0,
                    "https://github.com"+path+name, true);
            r.digest = digest;
            return r;
        }
        throw new java.io.IOException("无法核实官方安装包");
    }

    private static Release parse(String body, Target target) throws Exception {
        JSONObject root = new JSONObject(body);
        String tag = root.optString("tag_name", "");
        checkTag(tag);
        if (root.optBoolean("draft") || root.optBoolean("prerelease")) throw new java.io.IOException("非正式发布");
        String version = Release.normalize(tag);
        JSONArray assets = root.optJSONArray("assets");
        if (assets == null || assets.length() == 0) throw new java.io.IOException("发布信息不完整");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                String name = a.optString("name", "");
                if (!target.matchAsset(name)) continue;
                long size = a.optLong("size", 0L);
                String url = a.optString("browser_download_url", "");
                if(!UpdateCache.matches(target.kind,name) || !url.equals("https://github.com/"+target.repo+"/releases/download/"+tag+"/"+name))continue;
                Release release=new Release(tag,version,name,size,url,true);
                release.digest=a.optString("digest","");
                return release;
            }
        }
        return new Release(tag, version, null, 0L, null, false);
    }

    static HttpURLConnection open(String url) throws Exception {
        return configure((HttpURLConnection) new URL(url).openConnection());
    }

    static HttpURLConnection configure(HttpURLConnection conn) {
        conn.setConnectTimeout(CONNECT_TIMEOUT);
        conn.setReadTimeout(READ_TIMEOUT);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "MaaFast/1.4.3 (Android)");
        return conn;
    }

    static String readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 资源仓库最新版本戳（只取 version.json，几百字节） */    public static final String RESOURCE_VERSION_URL =
            "https://raw.githubusercontent.com/MaaAssistantArknights/MaaResource/main/resource/version.json";

    public static String fetchResourceVersion(String accel) throws Exception {
        Exception last = null;
        for (String prefix : new String[]{SYSTEM, ""}) {
            HttpURLConnection conn = null;
            try {
                conn = connection(prefix, RESOURCE_VERSION_URL);
                conn.setRequestProperty("Accept-Encoding", "identity");
                int code = conn.getResponseCode();
                if (code != 200) {
                    last = new Exception("HTTP " + code);
                    continue;
                }
                String body = readAll(conn.getInputStream());
                String v = PackFormat.readLastUpdated(body);
                if (v == null || v.isEmpty()) throw new Exception("version.json 解析失败");
                return v;
            } catch (Exception e) {
                last = e;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw last == null ? new Exception("无法获取资源版本") : last;
    }

    public static String human(long bytes) {
        if (bytes <= 0) return "?";
        double mb = bytes / (1024.0 * 1024.0);
        return mb >= 1024 ? String.format("%.1f GB", mb / 1024) : String.format("%.1f MB", mb);
    }
}
