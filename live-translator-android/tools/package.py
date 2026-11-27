"""Builds the unsigned APK: linked resources + classes.dex + native libraries (lib/<abi>/*.so).
resources.arsc and .png stay uncompressed; every stored entry is 4-byte aligned.
Usage: package.py linked.apk classes.dex out.apk [libdir]   (libdir contains <abi>/lib*.so)"""
import os, sys, zipfile
src, dex, out = sys.argv[1:4]
libdir = sys.argv[4] if len(sys.argv) > 4 else None
extra = [('classes.dex', open(dex, 'rb').read())]
if libdir:
    for abi in sorted(os.listdir(libdir)):
        for so in sorted(os.listdir(os.path.join(libdir, abi))):
            extra.append(('lib/%s/%s' % (abi, so), open(os.path.join(libdir, abi, so), 'rb').read()))
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(out, 'w') as zout:
    entries = [(i.filename, zin.read(i.filename)) for i in zin.infolist()] + extra
    for name, data in entries:
        stored = name == 'resources.arsc' or name.endswith('.png')
        zi = zipfile.ZipInfo(name, date_time=(2008, 1, 1, 0, 0, 0))
        zi.compress_type = zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED
        if stored:
            offset = zout.fp.tell() + 30 + len(zi.filename.encode())
            zi.extra = b'\0' * ((4 - offset % 4) % 4)
        zout.writestr(zi, data)
