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

    /** 默认候选；顺序无关，下载前会并发探测首包，谁先给合格响应谁上 */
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

    /**
     * 对候选线路做短采样测速（并发，默认每路 700 KB / 1.2 s），按实测吞吐降序。
     * raceProbe 只保证「能通」，真正快的站还得看吞吐，否则分块会摊到慢站上。
     */
    public static List<Route> rankBySpeed(String rawUrl, List<Route> routes, int probeBytes, int timeoutMs) {
        if (routes.size() <= 1) return routes;
        Thread[] ts = new Thread[routes.size()];
        for (int i = 0; i < routes.size(); i++) {
            final Route r = routes.get(i);
            ts[i] = new Thread(() -> r.speed = sampleSpeed(join(r.prefix, rawUrl), probeBytes, timeoutMs));
            ts[i].setDaemon(true);
            ts[i].start();
        }
        for (Thread t : ts) {
            try {
                t.join(timeoutMs + 2000L);
            } catch (InterruptedException ignored) {
            }
        }
        List<Route> out = new ArrayList<>(routes);
        java.util.Collections.sort(out, (a, b) -> Double.compare(b.speed, a.speed));
        return out;
    }

    static double sampleSpeed(String url, int probeBytes, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = open(url);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Range", "bytes=0-" + (probeBytes - 1));
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return 0;
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[64 * 1024];
            long got = 0;
            long start = System.currentTimeMillis();
            while (got < probeBytes) {
                int n = in.read(buf);
                if (n <= 0) break;
                got += n;
                if (System.currentTimeMillis() - start > timeoutMs) break;
            }
            long spent = Math.max(1, System.currentTimeMillis() - start);
            try {
                in.close();
            } catch (Exception ignored) {
            }
            return got * 1000.0 / spent;
        } catch (Exception e) {
            return 0;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * 并发探测（借鉴 Ghost Downloader 的 probeUrls）：
     * 每条线路只请求 1 字节，谁先返回合格响应谁排前面；失败的排最后当兜底。
     */
    public static List<Route> raceProbe(String rawUrl, List<String> prefixes, int perTimeoutMs) {
        final int n = prefixes.size();
        final Route[] got = new Route[n];
        final long[] at = new long[n];
        Thread[] ts = new Thread[n];
        final long t0 = System.currentTimeMillis();
        for (int i = 0; i < n; i++) {
            final int idx = i;
            ts[i] = new Thread(() -> {
                HttpURLConnection conn = null;
                try {
                    conn = open(join(prefixes.get(idx), rawUrl));
                    conn.setConnectTimeout(perTimeoutMs);
                    conn.setReadTimeout(perTimeoutMs);
                    conn.setRequestProperty("Accept-Encoding", "identity");
                    conn.setRequestProperty("Range", "bytes=0-0");
                    int code = conn.getResponseCode();
                    // 206 = 支持分片；200 = 也给整包，只能单流
                    if (code == 206 || code == 200) {
                        String ct = conn.getContentType();
                        boolean textish = ct != null && ct.toLowerCase(java.util.Locale.US).startsWith("text/");
                        if (!textish) {
                            got[idx] = new Route(prefixes.get(idx), code == 206);
                            at[idx] = System.currentTimeMillis() - t0;
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
            });
            ts[i].start();
        }
        for (Thread t : ts) {
            try {
                t.join(perTimeoutMs + 2000L);
            } catch (InterruptedException ignored) {
            }
        }
        List<Route> ok = new ArrayList<>();
        List<Route> bad = new ArrayList<>();
        List<Long> okAt = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (got[i] != null) {
                ok.add(got[i]);
                okAt.add(at[i]);
            } else {
                bad.add(new Route(prefixes.get(i), false));
            }
        }
        // 按响应耗时升序（学生数少，插入排序即可）
        for (int i = 1; i < ok.size(); i++) {
            for (int j = i; j > 0 && okAt.get(j) < okAt.get(j - 1); j--) {
                Route r = ok.get(j);
                Long v = okAt.get(j);
                ok.set(j, ok.get(j - 1));
                okAt.set(j, okAt.get(j - 1));
                ok.set(j - 1, r);
                okAt.set(j - 1, v);
            }
        }
        ok.addAll(bad);
        return ok;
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
                if (!out.contains(p)) out.add(p);
            }
        }
        for (String p : FALLBACK_ACCEL) {
            if (!out.contains(p)) out.add(p);
        }
        if (!out.contains("")) out.add("");
        return out;
    }

    public static String join(String prefix, String url) {
        return prefix.isEmpty() ? url : prefix + url;
    }

    /**
     * 按实测速度给候选前缀排序：每条并发拉一小段（默认 1.2 MB / 2.5 s 上限），
     * 快的排前面，失败或超时的扔到末尾（不剔除，仍可作兜底）。
     */
    public static List<String> orderBySpeed(String rawUrl, List<String> prefixes,
                                            int probeBytes, int timeoutMs) {
        if (prefixes.size() <= 1) return prefixes;
        final List<String> cand = prefixes;
        final double[] score = new double[cand.size()];
        final long[] got = new long[cand.size()];
        final long[] ms = new long[cand.size()];
        Thread[] ts = new Thread[cand.size()];
        for (int i = 0; i < cand.size(); i++) {
            final int idx = i;
            ts[i] = new Thread(() -> {
                String url = join(cand.get(idx), rawUrl);
                HttpURLConnection conn = null;
                try {
                    conn = open(url);
                    conn.setConnectTimeout(4000);
                    conn.setReadTimeout(timeoutMs);
                    conn.setRequestProperty("Accept-Encoding", "identity");
                    conn.setRequestProperty("Range", "bytes=0-" + (probeBytes - 1));
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) return;
                    InputStream in = conn.getInputStream();
                    byte[] buf = new byte[64 * 1024];
                    long start = System.currentTimeMillis();
                    long read = 0;
                    while (read < probeBytes) {
                        int n = in.read(buf);
                        if (n <= 0) break;
                        read += n;
                        if (System.currentTimeMillis() - start > timeoutMs) break;
                    }
                    long spent = Math.max(1, System.currentTimeMillis() - start);
                    got[idx] = read;
                    ms[idx] = spent;
                    if (read > 0) score[idx] = read * 1000.0 / spent;
                    try {
                        in.close();
                    } catch (Exception ignored) {
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
            });
            ts[i].start();
        }
        for (Thread t : ts) {
            try {
                t.join(timeoutMs + 3000L);
            } catch (InterruptedException ignored) {
            }
        }
        List<String> out = new ArrayList<>(cand);
        // 稳定排序：分数降序，失败（0）自然落底
        java.util.Collections.sort(out, (a, b) -> {
            double sa = score[cand.indexOf(a)];
            double sb = score[cand.indexOf(b)];
            return Double.compare(sb, sa);
        });
        return out;
    }

    /** 查询最新 release，并按 target 挑出本机架构的资产。 */
    public static Release fetchLatest(Target target, String accel) throws Exception {
        String api = "https://api.github.com/repos/" + target.repo + "/releases/latest";
        Exception last = null;
        for (String prefix : prefixes(accel)) {
            HttpURLConnection conn = null;
            try {
                conn = open(join(prefix, api));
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
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT);
        conn.setReadTimeout(READ_TIMEOUT);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "MaaFast/1.0 (Android)");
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
        for (String prefix : prefixes(accel)) {
            HttpURLConnection conn = null;
            try {
                conn = open(join(prefix, RESOURCE_VERSION_URL));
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
