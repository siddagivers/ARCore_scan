import numpy as np

from arcore_scan.depth_consistency import DepthConsistency
from arcore_scan.scan import Scan
from arcore_scan.synthetic import create


def test_multiple_views_reject_foreground_but_preserve_wall_and_unknown(tmp_path):
    scan = Scan(create(tmp_path/'plane', count=25))
    depth = scan.load_plane(scan.frames[12], 'dense')
    depth[29:32, 39:42] = 1000  # Other cameras see the wall at two metres.
    depth[20, 40] = 3000  # In other views the wall occludes this location.
    filtered = DepthConsistency(scan).filter(12, depth)
    assert not filtered[29:32, 39:42].any()
    assert filtered[20, 40] == 3000
    assert np.count_nonzero(filtered == 2000) == np.count_nonzero(depth == 2000)


def test_one_view_does_not_vote_multiple_times(tmp_path):
    scan = Scan(create(tmp_path/'plane', count=25))
    for f in scan.frames:
        f['dense_timestamp_ns'] = 1
    depth = scan.load_plane(scan.frames[12], 'dense')
    depth[30, 40] = 1000
    np.testing.assert_array_equal(DepthConsistency(scan).filter(12, depth), depth)
