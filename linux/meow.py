"""MaaMeow MAAPAK v1 delta generation. Runs without Linux root."""
import io, json, os, re, stat, struct, sys, zipfile, zlib
from pathlib import Path, PurePosixPath
from datetime import datetime

MAGIC = b"MAAPAK\x01\0"
HEADER = struct.Struct("<8s6I2Q32s16x")
ENTRY = struct.Struct("<4I2Q4I")
TOP = "MaaResource-main/resource/"
PKG = "com.aliothmoon.maameow"
PACK = "maa_overlay.pak"
MAX = 200 * 1024**2

def check(ok, message="MAAPAK 格式或校验异常"):
    if not ok:
        raise ValueError(message)

def stamp(s):
    check(isinstance(s, str) and re.fullmatch(r"\d{4}-\d\d-\d\d[ T]\d\d:\d\d:\d\d(?:\.\d{1,6})?", s),
          "资源时间戳无效")
    return datetime.fromisoformat(s)

def path_ok(s):
    check(s and len(s.encode()) < 2048 and not any(c in s for c in "\\:\0")
          and all(x not in ("", ".", "..") for x in s.split("/")), "资源路径异常")
    return s

def pad(n, align=8):
    return (-n) % align

def read_pack(f, delta):
    h = f.read(96)
    check(len(h) == 96)
    magic, flags, count, dirs, children, white, pool, off, size, ver = HEADER.unpack(h)
    check(magic == MAGIC and flags == int(delta) and not white, "不支持此资源层，保留原文件")
    version = ver.split(b"\0")[0].decode()
    stamp(version)
    check(0 < count <= 90000 and 96 <= off < 2**31 and 0 < size <= 64*1024**2)
    first = pool + pad(pool)
    check(size == first + count*48 + dirs*24 + children*12 + pad(children*12))
    f.seek(off)
    idx = f.read(size)
    check(len(idx) == size)
    entries = {}
    total = 0
    for i in range(count):
        start, length, _, _, pos, raw, n, crc, codec, _ = ENTRY.unpack_from(idx, first+i*48)
        check(start+length <= pool and codec in (0, 2) and pos+n <= off)
        name = path_ok(idx[start:start+length].decode())
        check(name not in entries and (not n or pos >= 96))
        total += raw
        check(not delta or (total <= 512*1024**2 and raw <= MAX))
        entries[name] = (raw, crc, pos, n, codec)
    return version, entries

def unpack(f, meta):
    length, crc, pos, n, codec = meta
    f.seek(pos)
    b = f.read(n)
    check(len(b) == n)
    if codec:
        obj = zlib.decompressobj(-15)
        b = obj.decompress(b, length+1)
        check(obj.eof and not obj.unused_data)
    check(len(b) == length and zlib.crc32(b) == crc)
    return b

def encode(items, version):
    stamp(version)
    out = io.BytesIO()
    out.write(bytes(96))
    names = sorted(items)
    folders = {""}
    for name in names:
        path_ok(name)
        folders.update(str(p) for p in PurePosixPath(name).parents if str(p) != ".")
    dirs = sorted(folders)
    check(not folders.intersection(items))
    children = {d: [] for d in dirs}
    pool = bytearray()
    offsets = {}
    for s in names + dirs:
        text = s.encode()
        length = len(text)
        base = len(text.rsplit(b"/", 1)[-1])
        offsets[s] = (len(pool), length, len(pool)+length-base, base)
        pool.extend(text+b"\0")
    files = bytearray()
    for i, name in enumerate(names):
        raw = items[name]
        ext = name.rsplit(".", 1)[-1].lower()
        page = int(ext == "onnx")
        codec, data = 0, raw
        if ext not in ("bin", "png", "onnx") and raw:
            obj = zlib.compressobj(6, zlib.DEFLATED, -15)
            comp = obj.compress(raw)+obj.flush()
            if len(comp) < len(raw):
                codec, data = 2, comp
        out.write(bytes(pad(out.tell(), 16384 if page else 8 if codec else 64)))
        files.extend(ENTRY.pack(*offsets[name], out.tell(), len(raw), len(data), zlib.crc32(raw), codec, page))
        out.write(data)
        children[name.rpartition("/")[0]].append((name, i))
    for i, d in enumerate(dirs):
        if d:
            children[d.rpartition("/")[0]].append((d, 0x80000000 | i))
    dt, ct = bytearray(), bytearray()
    for d in dirs:
        dt.extend(struct.pack("<6I", *offsets[d], len(ct)//12, len(children[d])))
        for name, ref in sorted(children[d]):
            ct.extend(struct.pack("<3I", *offsets[name][2:], ref))
    out.write(bytes(pad(out.tell(), 64)))
    start = out.tell()
    for block in (pool, bytes(pad(len(pool))), files, dt, ct, bytes(pad(len(ct)))):
        out.write(block)
    size = out.tell()-start
    out.seek(0)
    out.write(HEADER.pack(MAGIC, 1, len(items), len(dirs), len(ct)//12, 0, len(pool), start, size, version.encode()))
    return out.getvalue()

def generate(apk, archive, previous=None):
    with zipfile.ZipFile(apk) as base, base.open("assets/maa_base.pak") as f:
        current, baseline = read_pack(f, False)
    old = {}
    if previous:
        old_ver, old = read_pack(previous, True)
        current = max(current, old_ver, key=stamp)
    items, seen, total = {}, set(), 0
    with zipfile.ZipFile(archive) as z:
        for e in z.infolist():
            if not e.filename.startswith(TOP) or e.is_dir():
                continue
            name = path_ok(e.filename[len(TOP):])
            total += e.file_size
            check(name not in seen and not stat.S_ISLNK(e.external_attr>>16) and len(seen) < 90000
                  and total <= 512*1024**2 and e.file_size <= MAX, "资源 ZIP 条目异常")
            seen.add(name)
            if name == ".gitignore":
                continue
            if name == "version.json" or baseline.get(name, ())[:2] != (e.file_size, e.CRC):
                items[name] = z.read(e)
    check("version.json" in items and len(seen) > 1, "资源包不完整")
    version = json.loads(items["version.json"])["last_updated"]
    if stamp(version) <= stamp(current):
        return current, None, len(seen)
    for name in old.keys()-seen:
        items[name] = unpack(previous, old[name])
    data = encode(items, version)
    check(len(data) <= MAX)
    f = io.BytesIO(data)
    v, index = read_pack(f, True)
    check(v == version and index.keys() == items.keys())
    for name in index:
        check(unpack(f, index[name]) == items[name])
    return version, data, len(items)

def _identity(metadata):
    return metadata.st_dev, metadata.st_ino, metadata.st_size, metadata.st_mtime_ns


def commit(data, root, *, expected=None):
    root = Path(root)
    for n in ("files", "maa", "ro"):
        root /= n
        root.mkdir(mode=0o700, exist_ok=True)
        check(not root.is_symlink() and root.is_dir(), "资源目录异常")
    dest = root/PACK
    check(not dest.is_symlink())
    # The caller holds the updater workspace lock. Reuse just one private
    # staging name, even when the previous process was killed before rename.
    tmp = root/".maa-update-incoming"
    check(not tmp.is_symlink(), "暂存文件是链接")
    if tmp.exists():
        check(tmp.is_file() and tmp.stat().st_nlink == 1, "暂存文件类型异常")
        tmp.unlink()
    fd = os.open(tmp, os.O_WRONLY | os.O_EXCL | os.O_CREAT, 0o600)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        check(Path(tmp).read_bytes() == data)
        # An open pack remains readable through the old inode. If MaaMeow
        # wrote a newer overlay while we were preparing ours, leave it alone.
        if expected is not None:
            current = _identity(dest.lstat()) if dest.exists() else ()
            check(not dest.is_symlink() and current == expected,
                  "应用刚刚更新了资源，已保留现有版本，请重新检查")
        os.replace(tmp, dest)
        check(dest.read_bytes() == data)
    finally:
        tmp.unlink(missing_ok=True)

def apply(apk, archive, root):
    old = Path(root)/"files/maa/ro"/PACK
    check(not old.is_symlink())
    exists = old.is_file()
    with old.open("rb") if exists else io.BytesIO() as prev:
        expected = _identity(os.fstat(prev.fileno())) if exists else ()
        version, data, count = generate(apk, archive, prev if exists else None)
    if data is None:
        return "当前资源已是最新或更新 · "+version
    commit(data, root, expected=expected)
    return f"已更新 MaaMeow 资源 · {version} · {count} 项，下次加载时生效"

def authorized():
    check(os.geteuid() == 0, "需要本次 Linux 管理员授权")
    user = int(os.environ["PKEXEC_UID"])
    check(user >= 1000)
    config = json.loads(Path("/etc/droidloom/cell.json").read_bytes())
    store = Path(config["data_dir"])
    check(store in (Path(f"/var/lib/droidloom/users/{user}/data"),
                    Path(f"/var/lib/droidloom/users/{user}/host-storage")) and store.resolve() == store,
          "Droidloom 数据目录与当前用户不符")
    data = store/"data"
    check(data.resolve() == data)
    records = [x.split() for x in (data/"system/packages.list").read_text().splitlines()
               if x.startswith(PKG+" ")]
    check(len(records) == 1, "请先安装 MaaMeow")
    uid = int(records[0][1])
    check(10000 <= uid < 100000)
    roots = [p for p in (data/"user/0"/PKG, data/"data"/PKG)
             if p.resolve() == p and p.is_dir() and p.stat().st_uid == uid]
    check(roots, "无法核实安卓应用数据归属")
    apks = [p for p in (data/"app").glob("~~*/"+PKG+"-*/base.apk")
            if p.resolve() == p and p.is_file()]
    check(len(apks) == 1, "无法唯一定位 MaaMeow 安装包")
    with apks[0].open("rb") as apk:
        os.chdir(roots[0])
        os.setgroups([])
        os.setgid(uid)
        os.setuid(uid)
        check(os.geteuid() == uid)
        raw = sys.stdin.buffer.read(MAX+1)
        check(0 < len(raw) <= MAX)
        print(apply(apk, io.BytesIO(raw), Path(".")))

if __name__ == "__main__":
    try:
        authorized()
    except Exception as exc:
        sys.exit(str(exc))
