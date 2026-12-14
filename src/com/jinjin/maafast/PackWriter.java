package com.jinjin.maafast;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MAAPAK v1 写入器：数据区 → 索引 → 回填 96B Header。
 *
 * 端口自上游 pack-format/PackFormat.kt 的 PackStreamWriter + PackIndexSerializer，
 * 只实现「打包一组文件为 delta 包」这一条路径。
 */
public final class PackWriter {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    public static final class Entry {
        public String relPath;
        public String name;
        public long dataOffset;
        public long rawSize;
        public int compSize;
        public int crc32;
        public int codec;
        public int flags;
    }

    public static final class Meta {
        public int fileCount;
        public int dirCount;
        public int childCount;
        public int whiteoutCount;
        public int poolSize;
        public long indexOffset;
        public long indexSize;
    }

    public static final class Stats {
        public Meta meta;
        public String version;
        public int entries;
        public long storedBytes;
        public long compressedBytes;
    }

    private final OutputStream out;
    private final byte[] zeroChunk = new byte[PackFormat.ALIGN_PAGE];
    private long cursor;
    private long storedBytes;
    private long compressedBytes;

    private PackWriter(OutputStream out) {
        this.out = out;
    }

    /**
     * 写一个 delta/全量 pak。
     *
     * @param target 目标 .pak（先写临时文件，成功后再改名）
     */
    public static Stats build(File target, boolean isDelta, String version,
                              List<EntrySrc> sources) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".tmp." + System.nanoTime());
        Stats stats;
        BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(tmp), 256 * 1024);
        try {
            PackWriter writer = new PackWriter(bos);
            writer.writeZeros(PackFormat.HEADER_SIZE);
            List<Entry> entries = new ArrayList<>(sources.size());
            for (EntrySrc s : sources) {
                entries.add(writer.writePayload(s.relPath, s.raw, s.crc32, s.level));
            }
            Meta meta = writer.writeIndex(entries, new ArrayList<String>());
            bos.flush();
            stats = new Stats();
            stats.meta = meta;
            stats.version = version;
            stats.entries = entries.size();
            stats.storedBytes = writer.storedBytes;
            stats.compressedBytes = writer.compressedBytes;
        } finally {
            try {
                bos.close();
            } catch (IOException ignored) {
            }
        }
        writeHeader(tmp, stats.meta, isDelta, version);
        if (target.exists() && !target.delete()) throw new IOException("无法覆盖旧包：" + target);
        if (!tmp.renameTo(target)) throw new IOException("无法重命名临时包：" + target);
        return stats;
    }

    /** 待写入条目（调用方读好字节） */
    public static final class EntrySrc {
        public final String relPath;
        public final byte[] raw;
        public final int crc32;
        public final int level;

        public EntrySrc(String relPath, byte[] raw, int crc32, int level) {
            this.relPath = relPath;
            this.raw = raw;
            this.crc32 = crc32;
            this.level = level;
        }
    }

    // ------------------------------------------------------------ 数据区

    private void write(byte[] bytes, int off, int len) throws IOException {
        if (len <= 0) return;
        out.write(bytes, off, len);
        cursor += len;
    }

    private void write(byte[] bytes) throws IOException {
        write(bytes, 0, bytes.length);
    }

    private void writeZeros(int count) throws IOException {
        int rem = count;
        while (rem > 0) {
            int step = Math.min(rem, zeroChunk.length);
            out.write(zeroChunk, 0, step);
            rem -= step;
        }
        cursor += count;
    }

    private void padTo(int alignment) throws IOException {
        long aligned = PackFormat.alignUp(cursor, alignment);
        int pad = (int) (aligned - cursor);
        if (pad > 0) writeZeros(pad);
    }

    private Entry writePayload(String relPath, byte[] raw, int crcVal, int level) throws IOException {
        Entry e = new Entry();
        e.relPath = relPath;
        e.name = PackFormat.baseName(relPath);
        e.crc32 = crcVal;
        if (raw.length == 0) {
            e.dataOffset = 0L;
            e.rawSize = 0L;
            e.compSize = 0;
            e.codec = PackFormat.CODEC_STORED;
            e.flags = 0;
            return e;
        }
        if (PackFormat.isForcedStored(relPath)) {
            e.flags = PackFormat.isPageAligned(relPath) ? PackFormat.ENTRY_FLAG_PAGE_ALIGNED : 0;
            padTo(PackFormat.alignmentFor(PackFormat.CODEC_STORED, e.flags));
            e.dataOffset = cursor;
            write(raw);
            storedBytes += raw.length;
            e.rawSize = raw.length;
            e.compSize = raw.length;
            e.codec = PackFormat.CODEC_STORED;
            return e;
        }
        byte[] comp = PackFormat.deflateRaw(raw, level);
        if (comp.length < raw.length) {
            padTo(PackFormat.ALIGN_COMPRESSED);
            e.dataOffset = cursor;
            write(comp);
            compressedBytes += comp.length;
            e.rawSize = raw.length;
            e.compSize = comp.length;
            e.codec = PackFormat.CODEC_DEFLATE;
            e.flags = 0;
            return e;
        }
        padTo(PackFormat.ALIGN_STORED);
        e.dataOffset = cursor;
        write(raw);
        storedBytes += raw.length;
        e.rawSize = raw.length;
        e.compSize = raw.length;
        e.codec = PackFormat.CODEC_STORED;
        e.flags = 0;
        return e;
    }

    // ------------------------------------------------------------ 索引

    private Meta writeIndex(List<Entry> entries, List<String> whiteouts) throws IOException {
        List<Entry> sortedFiles = new ArrayList<>(entries);
        java.util.Collections.sort(sortedFiles, new java.util.Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return PackFormat.compareUnsignedUtf8(a.relPath, b.relPath);
            }
        });

        List<String> sortedWhiteouts = new ArrayList<>(whiteouts);
        if (sortedWhiteouts.size() > 1) {
            java.util.Collections.sort(sortedWhiteouts, new java.util.Comparator<String>() {
                @Override
                public int compare(String a, String b) {
                    return PackFormat.compareUnsignedUtf8(a, b);
                }
            });
        }

        java.util.TreeSet<String> dirSet = new java.util.TreeSet<>(new java.util.Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return PackFormat.compareUnsignedUtf8(a, b);
            }
        });
        dirSet.add("");
        for (Entry f : sortedFiles) addAncestorDirs(f.relPath, dirSet);
        List<String> sortedDirs = new ArrayList<>(dirSet);

        Map<String, Integer> dirIndex = new HashMap<>(sortedDirs.size() * 2);
        for (int i = 0; i < sortedDirs.size(); i++) dirIndex.put(sortedDirs.get(i), i);

        List<List<ChildRef>> dirChildren = new ArrayList<>(sortedDirs.size());
        for (int i = 0; i < sortedDirs.size(); i++) dirChildren.add(new ArrayList<ChildRef>());
        for (int i = 1; i < sortedDirs.size(); i++) {
            String d = sortedDirs.get(i);
            String parent = substringBeforeLast(d, '/');
            String name = substringAfterLast(d, '/');
            dirChildren.get(dirIndex.get(parent)).add(new ChildRef(name, true, i));
        }
        for (int i = 0; i < sortedFiles.size(); i++) {
            Entry f = sortedFiles.get(i);
            String parent = substringBeforeLast(f.relPath, '/');
            dirChildren.get(dirIndex.get(parent)).add(new ChildRef(f.name, false, i));
        }
        for (List<ChildRef> list : dirChildren) {
            java.util.Collections.sort(list, new java.util.Comparator<ChildRef>() {
                @Override
                public int compare(ChildRef a, ChildRef b) {
                    return PackFormat.compareUnsignedUtf8(a.name, b.name);
                }
            });
        }

        // 字符串池：path + '\0'，同名只存一份
        ByteArrayOutputStream pool = new ByteArrayOutputStream(Math.max(1024, sortedFiles.size() * 48));
        Map<String, int[]> pathOffs = new LinkedHashMap<>(sortedFiles.size() * 2);
        List<String> internOrder = new ArrayList<>();
        for (Entry f : sortedFiles) intern(pool, pathOffs, internOrder, f.relPath);
        for (String d : sortedDirs) intern(pool, pathOffs, internOrder, d);
        for (String w : sortedWhiteouts) intern(pool, pathOffs, internOrder, w);
        byte[] rawPool = pool.toByteArray();

        int totalChildren = 0;
        for (List<ChildRef> l : dirChildren) totalChildren += l.size();

        int poolPadded = PackFormat.alignUp8(rawPool.length);
        int fileTableSize = sortedFiles.size() * PackFormat.FILE_ENTRY_SIZE;
        int dirTableSize = sortedDirs.size() * PackFormat.DIR_ENTRY_SIZE;
        int childTablePadded = PackFormat.alignUp8(totalChildren * PackFormat.CHILD_ENTRY_SIZE);
        int whiteoutTableSize = sortedWhiteouts.size() * PackFormat.WHITEOUT_ENTRY_SIZE;
        long indexSize = (long) poolPadded + fileTableSize + dirTableSize + childTablePadded + whiteoutTableSize;

        padTo(PackFormat.ALIGN_STORED);
        long indexOffset = cursor;

        write(rawPool);
        if (poolPadded > rawPool.length) writeZeros(poolPadded - rawPool.length);

        ByteBuffer fileBuf = ByteBuffer.allocate(fileTableSize).order(ByteOrder.LITTLE_ENDIAN);
        for (Entry f : sortedFiles) {
            int[] p = pathOffs.get(f.relPath);
            int pOff = p[0];
            int pLen = p[1];
            int nLen = f.name.getBytes(UTF8).length;
            fileBuf.putInt(pOff);
            fileBuf.putInt(pLen);
            fileBuf.putInt(pOff + (pLen - nLen));
            fileBuf.putInt(nLen);
            fileBuf.putLong(f.dataOffset);
            fileBuf.putLong(f.rawSize);
            fileBuf.putInt(f.compSize);
            fileBuf.putInt(f.crc32);
            fileBuf.putInt(f.codec);
            fileBuf.putInt(f.flags);
        }
        write(fileBuf.array());

        ByteBuffer dirBuf = ByteBuffer.allocate(dirTableSize).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer childBuf = ByteBuffer.allocate(Math.max(1, childTablePadded)).order(ByteOrder.LITTLE_ENDIAN);
        int childCursor = 0;
        for (int idx = 0; idx < sortedDirs.size(); idx++) {
            String d = sortedDirs.get(idx);
            int[] p = pathOffs.get(d);
            int pOff = p[0];
            int pLen = p[1];
            String baseName = d.isEmpty() ? "" : substringAfterLast(d, '/');
            int nLen = baseName.getBytes(UTF8).length;
            List<ChildRef> children = dirChildren.get(idx);
            dirBuf.putInt(pOff);
            dirBuf.putInt(pLen);
            dirBuf.putInt(pOff + (pLen - nLen));
            dirBuf.putInt(nLen);
            dirBuf.putInt(childCursor);
            dirBuf.putInt(children.size());
            for (ChildRef c : children) {
                String tp = c.isDir ? sortedDirs.get(c.targetIdx) : sortedFiles.get(c.targetIdx).relPath;
                int[] t = pathOffs.get(tp);
                int cLen = c.name.getBytes(UTF8).length;
                int packed = (c.isDir ? PackFormat.CHILD_DIR_BIT : 0) | (c.targetIdx & PackFormat.CHILD_IDX_MASK);
                childBuf.putInt(t[0] + (t[1] - cLen));
                childBuf.putInt(cLen);
                childBuf.putInt(packed);
            }
            childCursor += children.size();
        }
        write(dirBuf.array());
        write(childBuf.array(), 0, childTablePadded);

        if (!sortedWhiteouts.isEmpty()) {
            ByteBuffer wBuf = ByteBuffer.allocate(whiteoutTableSize).order(ByteOrder.LITTLE_ENDIAN);
            for (String w : sortedWhiteouts) {
                int[] p = pathOffs.get(w);
                wBuf.putInt(p[0]);
                wBuf.putInt(p[1]);
            }
            write(wBuf.array());
        }

        Meta meta = new Meta();
        meta.fileCount = sortedFiles.size();
        meta.dirCount = sortedDirs.size();
        meta.childCount = totalChildren;
        meta.whiteoutCount = sortedWhiteouts.size();
        meta.poolSize = rawPool.length;
        meta.indexOffset = indexOffset;
        meta.indexSize = indexSize;
        return meta;
    }

    private static final class ChildRef {
        final String name;
        final boolean isDir;
        final int targetIdx;

        ChildRef(String name, boolean isDir, int targetIdx) {
            this.name = name;
            this.isDir = isDir;
            this.targetIdx = targetIdx;
        }
    }

    private static void intern(ByteArrayOutputStream pool, Map<String, int[]> pathOffs,
                               List<String> order, String s) {
        if (pathOffs.containsKey(s)) return;
        byte[] b = s.getBytes(UTF8);
        int off = pool.size();
        pool.write(b, 0, b.length);
        pool.write(0);
        pathOffs.put(s, new int[]{off, b.length});
        order.add(s);
    }

    private static void addAncestorDirs(String relPath, java.util.Set<String> out) {
        int slash = relPath.lastIndexOf('/');
        while (slash > 0) {
            String d = relPath.substring(0, slash);
            if (!out.add(d)) break;
            slash = d.lastIndexOf('/');
        }
    }

    private static void writeHeader(File packFile, Meta meta, boolean isDelta, String versionStr)
            throws IOException {
        RandomAccessFile raf = new RandomAccessFile(packFile, "rw");
        try {
            ByteBuffer hdr = ByteBuffer.allocate(PackFormat.HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            hdr.put(PackFormat.MAGIC);
            int flags = isDelta ? PackFormat.FLAG_DELTA : 0;
            if (meta.whiteoutCount > 0) flags |= PackFormat.FLAG_HAS_WHITEOUTS;
            hdr.putInt(flags);
            hdr.putInt(meta.fileCount);
            hdr.putInt(meta.dirCount);
            hdr.putInt(meta.childCount);
            hdr.putInt(meta.whiteoutCount);
            hdr.putInt(meta.poolSize);
            hdr.putLong(meta.indexOffset);
            hdr.putLong(meta.indexSize);
            byte[] vb = (versionStr == null ? "" : versionStr).getBytes(UTF8);
            byte[] verFixed = new byte[PackFormat.HDR_VERSION_BYTES];
            System.arraycopy(vb, 0, verFixed, 0, Math.min(vb.length, PackFormat.HDR_VERSION_BYTES - 1));
            hdr.put(verFixed);
            hdr.put(new byte[16]);
            raf.seek(0);
            raf.write(hdr.array());
        } finally {
            raf.close();
        }
    }

    private static String substringBeforeLast(String s, char c) {
        int i = s.lastIndexOf(c);
        return i < 0 ? "" : s.substring(0, i);
    }

    private static String substringAfterLast(String s, char c) {
        int i = s.lastIndexOf(c);
        return i < 0 ? s : s.substring(i + 1);
    }
}
