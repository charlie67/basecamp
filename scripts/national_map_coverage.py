"""
Builds application/src/main/resources/national-map-coverage.json: where each national map
in the TOPO layer applies, from Natural Earth's 10m outlines (public domain).

    pip install shapely pyshp
    # from https://www.naturalearthdata.com/downloads/10m-cultural-vectors/
    unzip ne_10m_admin_0_map_subunits.zip -d ne/sub
    unzip ne_10m_admin_1_states_provinces.zip -d ne/adm1
    python3 scripts/national_map_coverage.py ne application/src/main/resources/national-map-coverage.json

Each region is pushed about 10 km out to sea, so coastal tiles stay on the national map,
but never over another country's land. The region ids are what TopoTileService names.
"""
import json, sys
import shapefile
from shapely.geometry import shape, mapping, MultiPolygon, Polygon
from shapely.ops import unary_union

NE = sys.argv[1]
OUT = sys.argv[2]
SEA_BUFFER = 0.1     # degrees, about 10 km: keeps coastal tiles on the national map
SIMPLIFY = 0.01      # degrees, about 1 km

def load(path, key):
    r = shapefile.Reader(path)
    names = [f[0] for f in r.fields[1:]]
    for sr in r.iterShapeRecords():
        yield dict(zip(names, sr.record))[key], dict(zip(names, sr.record)), shape(sr.shape.__geo_interface__)

subunits = {}
land = []
for code, rec, geom in load(f'{NE}/sub/ne_10m_admin_0_map_subunits', 'SU_A3'):
    subunits.setdefault(code, []).append(geom)
    land.append(geom)
states = {}
for code, rec, geom in load(f'{NE}/adm1/ne_10m_admin_1_states_provinces', 'iso_3166_2'):
    states.setdefault(code, []).append(geom)
all_land = unary_union(land).buffer(0)

REGIONS = {
    # region id: (subunit codes, admin-1 codes)
    'GB': (['ENG', 'WLS', 'SCT'], []),
    'US': (['USB', 'USK', 'USH'], []),
    'CH': (['CHE', 'LIE'], []),
    'NO': (['NOW'], []),
    'DE': (['DEU'], []),
    'FR': (['FXX', 'FXC', 'GUF', 'MTQ', 'GLP', 'REU', 'MYT'], []),
    'ES': (['ESX', 'ESI', 'ESC', 'SEC', 'SEM'], []),
    'JP': (['JPX', 'JPY', 'JPS', 'JPH', 'JPK', 'JPO', 'JPV', 'JPB', 'JPI'], []),
    'CA': (['CAN'], []),
    'AU-NSW': ([], ['AU-NSW', 'AU-ACT']),
    'AU-TAS': (['AUA'], []),
    'AU': (['AUZ', 'AUA'], []),
}

features = []
for region, (subs, adm1) in REGIONS.items():
    parts = []
    for c in subs:
        if c not in subunits: sys.exit(f'missing subunit {c}')
        parts += subunits[c]
    for c in adm1:
        if c not in states: sys.exit(f'missing state {c}')
        parts += states[c]
    country = unary_union(parts).buffer(0)
    # Out to sea, but not over anyone else's land.
    others = all_land.difference(country.buffer(0.001))
    region_geom = country.buffer(SEA_BUFFER).difference(others).simplify(SIMPLIFY).buffer(0)
    polys = [region_geom] if isinstance(region_geom, Polygon) else list(region_geom.geoms)
    polys = [p for p in polys if p.area > 0.0005]
    geom = MultiPolygon(polys)
    def rnd(o):
        if isinstance(o, (list, tuple)):
            return [rnd(i) for i in o]
        return round(o, 3) if isinstance(o, float) else o
    features.append({'type': 'Feature', 'properties': {'region': region},
                     'geometry': {'type': 'MultiPolygon', 'coordinates': rnd(mapping(geom)['coordinates'])}})
    print(region, len(polys), 'polygons', sum(len(p.exterior.coords) for p in polys), 'points')

with open(OUT, 'w') as f:
    json.dump({'type': 'FeatureCollection',
               'features': features}, f, separators=(',', ':'))
