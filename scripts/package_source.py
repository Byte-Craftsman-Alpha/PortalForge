"""Package portable sources, excluding local user data, caches, builds, and credentials."""
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED
root=Path(__file__).resolve().parents[1]
out=root/'dist/downloads/portalforge-android.zip';out.parent.mkdir(parents=True,exist_ok=True)
files=['App.tsx','index.ts','app.json','package.json','package-lock.json','eas.json','tsconfig.json','README.md','LICENSE','vercel.json']
with ZipFile(out,'w',ZIP_DEFLATED,compresslevel=7,strict_timestamps=False) as z:
    for name in files:
        path=root/name
        if path.is_file():z.write(path,'PortalForge/'+name)
    for folder in ['assets','lib','components','modules','screens','tests','scripts']:
        for p in (root/folder).rglob('*'):
            if p.is_file() and not any(n in p.parts for n in ['__pycache__','build','.gradle','.cxx']):z.write(p,'PortalForge/'+str(p.relative_to(root)))
print('Android source package:',out.stat().st_size,'bytes')
