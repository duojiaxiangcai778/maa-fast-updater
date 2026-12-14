package com.jinjin.maafast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;

/**
 * MAAPAK v1 只读索引解析：拿「路径 → 元数据」与版本戳、flags。
 *
 * 用途：比对内置基线包，只为算出真正变化的条目；读现有 overlay 的版本与条目。
 */
public final class PackIndexReader {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    public static final class EntryMeta {
        public long dataOffset;
        public long rawSize;
        public int compSize;
        public int crc32;
        public int codec;
        public int flags;
    }

    public static final class Info {
        public int flags;
        public String version;
        public int fileCount;
        public int dirCount;
        public final Map<String, EntryMeta> entries = new HashMap<>();
    }

    private PackIndexReader() {
    }

    public static Info read(File pakFile) throws IOException {
        FileInputStream in = new FileInputStream(pakFile);
        try {
            return read(in);
        } finally {
            in.close();
        }
    }

    /** 从流的开头读（APK 内的 assets 条目流也适用，跳读数据区） */
    public static Info read(InputStream in) throws IOException {
        byte[] hdr = new byte[PackFormat.HEADER_SIZE];
        readFully(in, hdr);
        ByteBuffer h = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < PackFormat.MAGIC.length; i++) {
            if (hdr[i] != PackFormat.MAGIC[i]) throw new IOException("不是 MAAPAK v1 包");
        }
        Info info = new Info();
        info.flags = h.getInt(PackFormat.HDR_OFF_FLAGS);
        info.fileCount = h.getInt(PackFormat.HDR_OFF_FILE_COUNT);
        info.dirCount = h.getInt(PackFormat.HDR_OFF_DIR_COUNT);
        int poolSize = h.getInt(PackFormat.HDR_OFF_POOL_SIZE);
        long indexOffset = h.getLong(PackFormat.HDR_OFF_INDEX_OFFSET);
        long indexSize = h.getLong(PackFormat.HDR_OFF_INDEX_SIZE);
        info.version = readVersionString(hdr);

        if (indexSize <= 0 || indexSize > (64L << 20)) throw new IOException("索引大小异常：" + indexSize);
        long skip = indexOffset - PackFormat.HEADER_SIZE;
        if (skip < 0) throw new IOException("索引偏移异常：" + indexOffset);
        if (skip > 0) skipFully(in, skip);
        byte[] index = new byte[(int) indexSize];
        readFully(in, index);
        ByteBuffer idx = ByteBuffer.wrap(index).order(ByteOrder.LITTLE_ENDIAN);

        int poolPadded = PackFormat.alignUp8(poolSize);
        for (int i = 0; i < info.fileCount; i++) {
            int off = poolPadded + i * PackFormat.FILE_ENTRY_SIZE;
            if (off + PackFormat.FILE_ENTRY_SIZE > index.length) break;
            int pathOff = idx.getInt(off);
            int pathLen = idx.getInt(off + 4);
            if (pathOff < 0 || pathLen <= 0 || pathOff + pathLen > poolSize) continue;
            EntryMeta m = new EntryMeta();
            m.dataOffset = idx.getLong(off + 16);
            m.rawSize = idx.getLong(off + 24);
            m.compSize = idx.getInt(off + 32);
            m.crc32 = idx.getInt(off + 36);
            m.codec = idx.getInt(off + 40);
            m.flags = idx.getInt(off + 44);
            String rel = new String(index, pathOff, pathLen, UTF8);
            info.entries.put(rel, m);
        }
        return info;
    }

    static String readVersionString(byte[] hdr) {
        byte[] vb = new byte[PackFormat.HDR_VERSION_BYTES];
        System.arraycopy(hdr, PackFormat.HDR_OFF_VERSION, vb, 0, PackFormat.HDR_VERSION_BYTES);
        int end = 0;
        while (end < vb.length && vb[end] != 0) end++;
        return new String(vb, 0, end, UTF8);
    }

    /** 只读 96B header 拿版本（探测用） */
    public static String readVersion(InputStream in) throws IOException {
        byte[] hdr = new byte[PackFormat.HEADER_SIZE];
        readFully(in, hdr);
        return readVersionString(hdr);
    }

    static void readFully(InputStream in, byte[] buf) throws IOException {
        int read = 0;
        while (read < buf.length) {
            int n = in.read(buf, read, buf.length - read);
            if (n <= 0) throw new IOException("包被截断");
            read += n;
        }
    }

    static void skipFully(InputStream in, long count) throws IOException {
        long left = count;
        while (left > 0) {
            long n = in.skip(left);
            if (n <= 0) {
                if (in.read() < 0) throw new IOException("包被截断");
                n = 1;
            }
            left -= n;
        }
    }
}
