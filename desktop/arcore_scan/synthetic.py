"""Explicitly synthetic multi-view plane, for verification without an Android device."""
import json
from pathlib import Path
import numpy as np
from PIL import Image
from .scan import VERSION

def create(destination, count=12):
    root = Path(destination)
    root.mkdir(parents=True, exist_ok=False)
    (root/'metadata.json').write_text(json.dumps({'schema':VERSION,'complete':True,'frame_count':count,'synthetic':True}))
    frames=[]
    w,h=80,60
    for i in range(count):
        folder=root/f'{i:06d}'
        folder.mkdir()
        # Plane at AR world Z=-2. Camera translates X only.
        t=np.eye(4); t[0,3]=(i-count/2)*.025
        d=np.full((h,w),2000,dtype='<u2'); d.tofile(folder/'raw.bin'); d.tofile(folder/'dense.bin')
        np.full((h,w),255,dtype='u1').tofile(folder/'confidence.bin')
        rgb=np.full((h,w,3),[80,160,220],dtype='u1')
        Image.fromarray(rgb).save(folder/'rgb.jpg')
        (folder/'rgb.yuv').write_bytes(bytes(w*h*3//2))
        k=dict(width=w,height=h,fx=70.,fy=70.,cx=w/2,cy=h/2)
        ts=1_000_000_000+i*200_000_000
        f=dict(id=i,frame_timestamp_ns=ts,rgb_timestamp_ns=ts,raw_timestamp_ns=ts,dense_timestamp_ns=ts,confidence_timestamp_ns=ts,raw_depth_new=True,tracking='TRACKING',depth_size=[w,h],rgb_size=[w,h],texture_intrinsics=k,image_intrinsics=k,texture_to_image_pixels=[[0,0],[w,0],[0,h]],pose_arcore_column_major=t.flatten(order='F').tolist(),quaternion_xyzw=[0,0,0,1],translation_m=t[:3,3].tolist(),display_rotation=0)
        for key,name in [('raw','raw.bin'),('dense','dense.bin'),('confidence','confidence.bin'),('rgb','rgb.jpg'),('yuv','rgb.yuv')]:
            f[key]=f'{i:06d}/{name}'
        frames.append(f)
    (root/'frames.jsonl').write_text(''.join(json.dumps(f)+'\n' for f in frames))
    return root
