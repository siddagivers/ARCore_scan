"""Strict scan reader and bounded, traversal-safe ZIP64 import."""
from pathlib import Path, PurePosixPath
import json
import shutil
import zipfile
from importlib.resources import files
from jsonschema import Draft202012Validator
import numpy as np
from PIL import Image

VERSION = "arcore-scan/1"
PARTIAL_VERSION = "arcore-scan/2"

def safe_path(root, relative):
    if not isinstance(relative, str) or "\\" in relative or ":" in relative:
        raise ValueError("Invalid relative scan path")
    p = PurePosixPath(relative)
    if p.is_absolute() or ".." in p.parts or not p.parts:
        raise ValueError("Path escapes scan directory")
    target = (root / relative).resolve()
    if not target.is_relative_to(root.resolve()):
        raise ValueError("Path escapes scan directory")
    return target

def extract_scan(archive, destination, max_bytes=100*1024**3):
    destination = Path(destination)
    destination.mkdir(parents=True, exist_ok=False)
    try:
        with zipfile.ZipFile(archive) as z:
            if sum(i.file_size for i in z.infolist()) > max_bytes:
                raise ValueError("Archive exceeds import limit")
            seen = set()
            for entry in z.infolist():
                path = safe_path(destination, entry.filename.rstrip('/'))
                if path in seen or ((entry.external_attr >> 16) & 0o170000) == 0o120000:
                    raise ValueError("Duplicate archive entry or symbolic link")
                seen.add(path)
                if entry.is_dir():
                    path.mkdir(parents=True, exist_ok=True)
                else:
                    path.parent.mkdir(parents=True, exist_ok=True)
                    with z.open(entry) as src, path.open('xb') as dst:
                        shutil.copyfileobj(src, dst, 1024*1024)
        return destination
    except Exception:
        shutil.rmtree(destination)
        raise

class Scan:
    def __init__(self, directory, recover=False):
        self.root = Path(directory).resolve()
        self.metadata = json.loads((self.root / "metadata.json").read_text())
        self.partial = self.metadata.get("schema") == PARTIAL_VERSION
        if self.metadata.get("schema") not in (VERSION, PARTIAL_VERSION):
            raise ValueError("Unsupported scan schema")
        self.warnings = []
        self.frames = []
        lines = (self.root / "frames.jsonl").read_text().splitlines()
        for i, line in enumerate(lines):
            try:
                self.frames.append(json.loads(line))
            except json.JSONDecodeError:
                if recover and not self.metadata.get('complete',False) and i == len(lines)-1:
                    self.warnings.append("Ignored truncated final manifest line")
                else:
                    raise ValueError(f"Invalid manifest line {i+1}") from None
        if not self.frames:
            raise ValueError("Scan has no committed frames")
        if not self.metadata.get("complete", False):
            self.warnings.append("Interrupted scan: using committed frames only")
        if self.metadata.get("complete") and self.metadata.get("frame_count") != len(self.frames):
            raise ValueError("Frame count mismatch")

    def validate(self):
        schema_name = 'frame-v2.schema.json' if self.partial else 'frame.schema.json'
        schema = json.loads(files('arcore_scan').joinpath(schema_name).read_text())
        validator = Draft202012Validator(schema)
        previous = -1
        raw_seen = set()
        ids = set()
        for f in self.frames:
            validator.validate(f)
            if f["id"] in ids or f["frame_timestamp_ns"] <= previous:
                raise ValueError("Duplicate frame ID or non-increasing timestamp")
            ids.add(f["id"])
            previous = f["frame_timestamp_ns"]
            if f["tracking"] != "TRACKING":
                raise ValueError("Untracked frame cannot be reconstructed")
            t = np.asarray(f["pose_arcore_column_major"], dtype=float).reshape(4, 4, order="F")
            r = t[:3, :3]
            if not np.isfinite(t).all() or not np.allclose(t[3], [0,0,0,1], atol=1e-5) or not np.allclose(r.T@r, np.eye(3), atol=1e-4) or not np.isclose(np.linalg.det(r), 1, atol=1e-4):
                raise ValueError("Invalid rigid camera pose")
            q = np.asarray(f['quaternion_xyzw'],dtype=float)
            if not np.allclose(t[:3,3],f['translation_m'],atol=1e-5) or not np.isfinite(q).all() or not np.isclose(np.linalg.norm(q),1,atol=1e-4):
                raise ValueError('Pose translation or quaternion mismatch')
            x,y,z,qw=q
            qr=np.array([[1-2*(y*y+z*z),2*(x*y-z*qw),2*(x*z+y*qw)],
                         [2*(x*y+z*qw),1-2*(x*x+z*z),2*(y*z-x*qw)],
                         [2*(x*z-y*qw),2*(y*z+x*qw),1-2*(x*x+y*y)]])
            if not np.allclose(qr,r,atol=1e-4):
                raise ValueError('Quaternion and pose rotation disagree')
            for key in ("texture_intrinsics", "image_intrinsics"):
                k = f[key]
                values = np.asarray([k[n] for n in ('fx','fy','cx','cy','width','height')])
                if not np.isfinite(values).all() or min(k['fx'],k['fy'],k['width'],k['height']) <= 0:
                    raise ValueError("Invalid camera calibration")
            corners = np.asarray(f['texture_to_image_pixels'], dtype=float)
            if corners.shape != (3,2) or not np.isfinite(corners).all() or abs(np.linalg.det(np.stack([corners[1]-corners[0], corners[2]-corners[0]]))) < 1e-8:
                raise ValueError("Invalid RGB alignment")
            raw_ts = f['raw_timestamp_ns']
            if f['raw_depth_new'] != (raw_ts is not None and raw_ts not in raw_seen):
                raise ValueError("Incorrect new/reprojected raw-depth flag")
            raw_seen.add(f['raw_timestamp_ns'])
            for source in ('raw', 'dense', 'confidence'):
                if (f[source] is None) != (f[source + '_timestamp_ns'] is None):
                    raise ValueError(f'Inconsistent {source} path and timestamp')
            has_depth_grid = any(f[source] is not None for source in ('raw', 'dense', 'confidence'))
            if has_depth_grid != (f['depth_size'] is not None):
                raise ValueError('Inconsistent depth dimensions')
            if not self.partial and f['rgb_timestamp_ns'] != f['frame_timestamp_ns']:
                raise ValueError("RGB and camera pose timestamps differ")
            if not self.partial and f['confidence_timestamp_ns'] != f['raw_timestamp_ns']:
                raise ValueError("Raw depth and confidence timestamps differ")
            self.load(f)
        return self.warnings

    def load(self, f):
        arrays = []
        for key, dtype in (("raw", '<u2'), ("dense", '<u2'), ("confidence", 'u1')):
            if self.partial and f[key] is None:
                arrays.append(None)
                continue
            w, h = f['depth_size']
            if not (0 < w <= 8192 and 0 < h <= 8192):
                raise ValueError("Invalid depth dimensions")
            path = safe_path(self.root, f[key])
            expected = w*h*np.dtype(dtype).itemsize
            if path.stat().st_size != expected:
                raise ValueError(f"Wrong payload size: {key}")
            arrays.append(np.fromfile(path, dtype=dtype).reshape(h,w))
        rw, rh = f['rgb_size']
        # Original planar YUV420 is retained; JPEG is a convenience derivative.
        yuv = safe_path(self.root, f['yuv'])
        if yuv.stat().st_size != rw*rh + 2*((rw+1)//2)*((rh+1)//2):
            raise ValueError("Wrong original YUV payload size")
        with Image.open(safe_path(self.root, f['rgb'])) as image:
            if image.size != (rw,rh):
                raise ValueError("RGB dimensions mismatch")
            rgb = np.asarray(image.convert('RGB'))
        return *arrays, rgb
