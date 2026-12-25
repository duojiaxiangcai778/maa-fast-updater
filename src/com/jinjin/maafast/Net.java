package com.jinjin.maafast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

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
            if (code == 206) {
                String h = conn.getHeaderField("Content-Range");
                if (h == null) return null;
                long total = Long.parseLong(h.substring(h.lastIndexOf('/') + 1));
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

    /** 查询最新 release，并按 target 挑出本机架构的资产。 */
    public static Release fetchLatest(Target target, String accel) throws Exception {
        String api = "https://api.github.com/repos/" + target.repo + "/releases/latest";
        Exception last = null;
        for (String prefix : new String[]{SYSTEM, ""}) {
            HttpURLConnection conn = null;
            try {
                conn = connection(prefix, api);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                int code = conn.getResponseCode();
                if (code != 200) {
                    last = new Exception("HTTP " + code);
                    continue;
                }
                String body = readAll(conn.getInputStream());
                return parse(body, target);
            } catch (Exception e) {
                last = e;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw last == null ? new Exception("无法连接 GitHub") : last;
    }

    private static Release parse(String body, Target target) throws Exception {
        JSONObject root = new JSONObject(body);
        String tag = root.optString("tag_name", "");
        String version = Release.normalize(tag);
        JSONArray assets = root.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                String name = a.optString("name", "");
                if (!target.matchAsset(name)) continue;
                long size = a.optLong("size", 0L);
                String url = a.optString("browser_download_url", "");
                if(!name.matches("[a-zA-Z0-9_.+-]+") || !url.startsWith("https://github.com/"+target.repo+"/releases/download/"))continue;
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
        conn.setRequestProperty("User-Agent", "MaaFast/1.4.2 (Android)");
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
