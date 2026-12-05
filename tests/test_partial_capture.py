import json

import numpy as np
import pytest

from arcore_scan.reconstruct import Settings, reconstruct
from arcore_scan.scan import PARTIAL_VERSION, Scan
from arcore_scan.synthetic import create


def recording(tmp_path, sources):
    root = create(tmp_path / 'recording', count=len(sources))
    scan = Scan(root)
    scan.metadata['schema'] = PARTIAL_VERSION
    (root / 'metadata.json').write_text(json.dumps(scan.metadata))
    for frame, available in zip(scan.frames, sources):
        frame['rgb_timestamp_ns'] += 3_000_000_000
        frame['android_camera_timestamp_ns'] = frame['rgb_timestamp_ns']
        frame['confidence_timestamp_ns'] += 1000
        for key in {'raw', 'dense', 'confidence'} - set(available):
            (root / frame[key]).unlink()
            frame[key] = None
            frame[key + '_timestamp_ns'] = None
        frame['raw_depth_new'] = 'raw' in available
        if not available:
            frame['depth_size'] = None
    (root / 'frames.jsonl').write_text(''.join(json.dumps(f) + '\n' for f in scan.frames))
    return Scan(root)


def test_rgb_warmup_then_independent_depth(tmp_path):
    scan = recording(tmp_path, [[], ['dense'], ['raw', 'confidence']])
    assert scan.validate() == []
    assert scan.load(scan.frames[0])[:3] == (None, None, None)
    for mode in ('raw', 'dense'):
        cloud = reconstruct(scan, Settings(source=mode))
        assert len(cloud.points) > 100
        np.testing.assert_allclose(np.asarray(cloud.points)[:, 2], -2)


def test_rgb_only_allows_inspection_and_reports_absent_geometry(tmp_path):
    scan = recording(tmp_path, [[]])
    assert scan.validate() == []
    assert scan.load(scan.frames[0])[3].shape == (60, 80, 3)
    for mode in ('raw', 'dense'):
        with pytest.raises(ValueError, match=f'No {mode} depth'):
            reconstruct(scan, Settings(source=mode))


def test_missing_confidence_requires_explicit_unfiltered_raw(tmp_path):
    scan = recording(tmp_path, [['raw']])
    with pytest.raises(ValueError, match='missing confidence'):
        reconstruct(scan, Settings())
    assert len(reconstruct(scan, Settings(confidence=0)).points) > 100
    scan.frames[0]['dense_timestamp_ns'] = 1
    with pytest.raises(ValueError, match='Inconsistent dense'):
        scan.validate()
