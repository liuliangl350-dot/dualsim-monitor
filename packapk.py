import sys, zipfile, os

base = sys.argv[1]
out = sys.argv[2]
dex = sys.argv[3]
init = sys.argv[4]

with zipfile.ZipFile(base) as zin, zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as zout:
    for it in zin.infolist():
        zout.writestr(it, zin.read(it.filename))
    zout.write(dex, 'classes.dex')
    with open(init, 'rb') as f:
        zout.writestr('assets/xposed_init', f.read())

print('packed', out, os.path.getsize(out))
