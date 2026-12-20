package com.jinjin.maafast;

/** 一次 release 查询的结果。 */
public class Release {
    public final String tag;         // v0.30.0
    public final String version;     // 0.30.0
    public final String assetName;   // MaaMeow-v0.30.0-arm64-v8a.apk
    public final long size;
    public final String url;         // github 原始下载地址
    public final boolean hasAsset;
    public String digest;

    public Release(String tag, String version, String assetName, long size, String url, boolean hasAsset) {
        this.tag = tag;
        this.version = version;
        this.assetName = assetName;
        this.size = size;
        this.url = url;
        this.hasAsset = hasAsset;
    }

    public static String normalize(String tag) {
        if (tag == null) return "";
        String v = tag.trim();
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1);
        return v;
    }

    /** 只比较数字段，忽略 -beta 之类的后缀。 */
    public static int compare(String a, String b) {
        int[] x = nums(a), y = nums(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xi = i < x.length ? x[i] : 0;
            int yi = i < y.length ? y[i] : 0;
            if (xi != yi) return xi < yi ? -1 : 1;
        }
        return 0;
    }

    private static int[] nums(String s) {
        if (s == null || s.isEmpty()) return new int[0];
        String base = s;
        int dash = base.indexOf('-');
        if (dash > 0) base = base.substring(0, dash);
        String[] parts = base.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", ""));
            } catch (Exception e) {
                out[i] = 0;
            }
        }
        return out;
    }
}
