"""Optional SMB2/3 transfer to a mounted share; credentials are never persisted.

Use a unique destination and rename a temporary file only after upload completes.
The caller supplies credentials at runtime (getpass is suitable for the CLI).
"""
from pathlib import Path
import uuid

def upload_file(source, server, share, folder, username, password, progress=lambda n:None):
    import smbclient
    if any(c in server for c in '\\/:') or any(c in share for c in '\\/:'):
        raise ValueError('Invalid SMB server or share')
    parts=folder.replace('\\','/').split('/') if folder else []
    if any(p in ('.','..') or ':' in p for p in parts): raise ValueError('Invalid destination folder')
    source=Path(source)
    root='\\\\'+server+'\\'+share+('\\'+'\\'.join(parts) if parts else '')
    destination=root+'\\'+source.name
    temporary=destination+'.'+uuid.uuid4().hex+'.partial'
    smbclient.register_session(server,username=username,password=password,encrypt=True)
    try:
        if smbclient.path.exists(destination): raise FileExistsError(destination)
        total=source.stat().st_size; sent=0
        with source.open('rb') as src, smbclient.open_file(temporary,mode='xb') as dst:
            while block:=src.read(1024*1024):
                dst.write(block); sent+=len(block); progress(sent/max(1,total))
        smbclient.rename(temporary,destination)
    except Exception:
        if smbclient.path.exists(temporary): smbclient.remove(temporary)
        raise
    finally: smbclient.delete_session(server)
    return destination
