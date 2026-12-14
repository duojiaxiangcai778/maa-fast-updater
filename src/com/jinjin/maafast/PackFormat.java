package com.jinjin.maafast;

import java.io.ByteArrayOutputStream;
import java.util.zip.Deflater;

/**
 * MAAPAK v1 二进制常量与共享规则。
 *
 * 对齐上游 MaaMeow 的 pack-format/PackFormat.kt（与 native pack_format.h 一致），
 * 用于读写 APK 内置的 maa_base.pak 与内部存储里的 maa_overlay.pak。
 */
public final class PackFormat {

    public static final byte[] MAGIC = {'M', 'A', 'A', 'P', 'A', 'K', 1, 0};

    public static final int HEADER_SIZE = 96;
    public static final int FILE_ENTRY_SIZE = 48;
    public static final int DIR_ENTRY_SIZE = 24;
    public static final int CHILD_ENTRY_SIZE = 12;
    public static final int WHITEOUT_ENTRY_SIZE = 8;

    // Header 96B 字段偏移
    public static final int HDR_OFF_FLAGS = 8;
    public static final int HDR_OFF_FILE_COUNT = 12;
    public static final int HDR_OFF_DIR_COUNT = 16;
    public static final int HDR_OFF_CHILD_COUNT = 20;
    public static final int HDR_OFF_WHITEOUT_COUNT = 24;
    public static final int HDR_OFF_POOL_SIZE = 28;
    public static final int HDR_OFF_INDEX_OFFSET = 32;
    public static final int HDR_OFF_INDEX_SIZE = 40;
    public static final int HDR_OFF_VERSION = 48;
    public static final int HDR_VERSION_BYTES = 32;

    public static final int FLAG_DELTA = 1;
    public static final int FLAG_HAS_WHITEOUTS = 2;

    public static final int CODEC_STORED = 0;
    public static final int CODEC_DEFLATE = 2;

    public static final int ENTRY_FLAG_PAGE_ALIGNED = 1;
    public static final int CHILD_DIR_BIT = 0x80000000;
    public static final int CHILD_IDX_MASK = 0x7FFFFFFF;

    public static final int ALIGN_PAGE = 16384;
    public static final int ALIGN_STORED = 64;
    public static final int ALIGN_COMPRESSED = 8;

    public static final String BASE_PACK_FILE_NAME = "maa_base.pak";
    public static final String OVERLAY_PACK_FILE_NAME = "maa_overlay.pak";
    public static final String VERSION_FILE = "version.json";

    private PackFormat() {
    }

    /** 这些扩展名不压缩直接存（读取侧按 64B 对齐/页对齐零拷贝） */
    public static boolean isForcedStored(String relPath) {
        String ext = extension(relPath);
        return "onnx".equals(ext) || "bin".equals(ext) || "png".equals(ext);
    }

    public static boolean isPageAligned(String relPath) {
        return "onnx".equals(extension(relPath));
    }

    public static String extension(String relPath) {
        int dot = relPath.lastIndexOf('.');
        int slash = relPath.lastIndexOf('/');
        if (dot < 0 || dot < slash) return "";
        return relPath.substring(dot + 1).toLowerCase(java.util.Locale.US);
    }

    public static String baseName(String relPath) {
        int slash = relPath.lastIndexOf('/');
        return slash < 0 ? relPath : relPath.substring(slash + 1);
    }

    public static int alignUp8(int v) {
        return (v + 7) & ~7;
    }

    public static long alignUp(long v, int align) {
        long mask = (long) align - 1L;
        return (v + mask) & ~mask;
    }

    public static int alignmentFor(int codec, int flags) {
        if ((flags & ENTRY_FLAG_PAGE_ALIGNED) != 0) return ALIGN_PAGE;
        return codec == CODEC_DEFLATE ? ALIGN_COMPRESSED : ALIGN_STORED;
    }

    /** raw deflate（无 zlib 头），与上游 deflateRaw 一致 */
    public static byte[] deflateRaw(byte[] raw, int level) {
        Deflater deflater = new Deflater(level, true);
        try {
            deflater.setInput(raw);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, raw.length / 4));
            byte[] buf = new byte[64 * 1024];
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    /** 无符号 UTF-8 字典序（与读取侧索引排序一致） */
    public static int compareUnsignedUtf8(String a, String b) {
        return compareUnsignedUtf8(a.getBytes(java.nio.charset.Charset.forName("UTF-8")),
                b.getBytes(java.nio.charset.Charset.forName("UTF-8")));
    }

    public static int compareUnsignedUtf8(byte[] a, byte[] b) {
        int min = Math.min(a.length, b.length);
        for (int i = 0; i < min; i++) {
            int d = (a[i] & 0xFF) - (b[i] & 0xFF);
            if (d != 0) return d;
        }
        return a.length - b.length;
    }

    /** 从 version.json 里取 last_updated */
    public static String readLastUpdated(String versionJson) {
        if (versionJson == null) return null;
        int k = versionJson.indexOf("\"last_updated\"");
        if (k < 0) return null;
        int colon = versionJson.indexOf(':', k);
        if (colon < 0) return null;
        int q1 = versionJson.indexOf('"', colon + 1);
        if (q1 < 0) return null;
        int q2 = versionJson.indexOf('"', q1 + 1);
        if (q2 < 0) return null;
        return versionJson.substring(q1 + 1, q2);
    }

    /** version 戳形如 "2026-12-13 14:41:35.000"，定宽可直接字典序比较 */
    public static int compareVersion(String a, String b) {
        String x = a == null ? "" : a.trim();
        String y = b == null ? "" : b.trim();
        if (x.isEmpty() || y.isEmpty()) return 0;
        return x.compareTo(y);
    }
}
