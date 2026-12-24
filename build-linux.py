"""Build the Linux zipapp with the standard library only."""
from pathlib import Path
import zipapp, zipfile
base=Path(__file__).resolve().parent
dest=base/'dist/maa-fast-linux.pyz'
dest.parent.mkdir(exist_ok=True)
zipapp.create_archive(base/'linux',target=dest,interpreter='/usr/bin/env python3',compressed=True,
                      filter=lambda f: f.name in ('__main__.py','meow.py','maa_transfer.py','maa_view.py'))
with zipfile.ZipFile(dest, 'a') as archive:
    archive.write(base/'res/mipmap-xxhdpi/ic_launcher.png', 'maa-fast.png')
dest.chmod(0o755)
print(dest.name,dest.stat().st_size)
