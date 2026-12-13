"""
Builds the outline in frontend/src/lib/britain.ts: Great Britain and about 25 km of sea
around it, but not Ireland, the Isle of Man or France, from Natural Earth's 10m outlines
(public domain). Over it, the Topographic layer's 2D map draws OS's British National Grid map.

    pip install shapely pyshp
    unzip ne_10m_admin_0_map_subunits.zip -d ne/sub
    python3 scripts/britain_outline.py ne

prints the rings, to paste in as BRITAIN.
"""
import json, sys
import shapefile
from shapely.geometry import shape, Polygon
from shapely.ops import unary_union
NE = sys.argv[1]
r = shapefile.Reader(f'{NE}/sub/ne_10m_admin_0_map_subunits')
names = [f[0] for f in r.fields[1:]]
gb, other = [], []
for sr in r.iterShapeRecords():
    code = dict(zip(names, sr.record))['SU_A3']
    (gb if code in ('ENG', 'WLS', 'SCT') else other).append(shape(sr.shape.__geo_interface__))
britain = unary_union(gb).buffer(0)
others = unary_union(other).buffer(0).difference(britain.buffer(0.001))
zone = britain.buffer(0.25).difference(others).simplify(0.02).buffer(0)
polys = [zone] if isinstance(zone, Polygon) else list(zone.geoms)
polys = [p for p in polys if p.area > 0.01]
rings = [[[round(x, 2), round(y, 2)] for x, y in p.exterior.coords] for p in polys]
print(len(rings), 'rings', sum(len(r) for r in rings), 'points', file=sys.stderr)
print(json.dumps(rings, separators=(',', ':')))
