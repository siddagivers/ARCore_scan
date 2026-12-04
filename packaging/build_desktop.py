"""Run from the repository root in an environment installed with .[package]."""
import subprocess
import sys
from pathlib import Path
from PyInstaller.utils.hooks import collect_data_files, collect_dynamic_libs

root=Path(__file__).resolve().parents[1]
command=[sys.executable,'-m','PyInstaller','--noconfirm','--onedir','--name','ARCoreScan','--paths',str(root/'desktop'),
         '--collect-data','arcore_scan','--hidden-import','open3d','--hidden-import','trimesh',
         '--exclude-module','torch','--exclude-module','tensorflow',
         '--exclude-module','matplotlib','--exclude-module','IPython','--exclude-module','jupyter',
         '--exclude-module','sklearn']
for source,target in collect_dynamic_libs('open3d'):
    command+=['--add-binary',source+';'+target if sys.platform=='win32' else source+':'+target]
for source,target in collect_data_files('open3d',includes=['resources/*','*.json']):
    command+=['--add-data',source+';'+target if sys.platform=='win32' else source+':'+target]
command.append(str(root/'packaging'/'desktop_entry.py'))
subprocess.run(command,cwd=root,check=True)
