import csv
import json
import zipfile
from shapely import Point, STRtree, make_valid
from shapely.geometry import shape, mapping
from .features import DATA

def records(file):
    with (DATA/file).open(encoding='utf-8-sig') as f:
        return list(csv.DictReader(f))

def normalize(s):
    return ''.join(s.lower().split())

class Locations:
    def __init__(self):
        communes = {r['commune_code']:r for r in records('CambodiaCommuneList2025.csv')}
        provinces = {r['province_code']:r['province_en'] for r in records('CambodiaProvinceList2025.csv')}
        with zipfile.ZipFile(DATA/'boundaries.zip') as z:
            features = json.loads(z.read('khm_admin3.geojson'))['features']
        self.items, self.polygons = [], []
        self.by_id = {}
        for f in features:
            p = f['properties']
            pc = p['adm1_srcid'].removeprefix('KH').zfill(2)
            dc = p['adm2_srcid'].removeprefix('KH').zfill(4)
            cc = p['adm3_srcid'].removeprefix('KH').zfill(6)
            row = communes.get(cc)
            matched = bool(row and row['district_code']==dc and row['province_code']==pc and
                           normalize(row['commune_en'])==normalize(p['adm3_name']))
            poly = shape(f['geometry'])
            if not poly.is_valid:
                poly = make_valid(poly)
            center = poly.representative_point()
            uid = p['adm3_pcode']
            item = dict(id=uid,province=provinces[pc],code=int(pc),district=p['adm2_name'],
                        district_id=p['adm2_pcode'],commune=row["commune_en"][:1].upper()+row["commune_en"][1:] if matched else p["adm3_name"],
                        local_match=matched,lat=center.y,lon=center.x)
            self.by_id[uid]=len(self.items)
            self.items.append(item)
            self.polygons.append(poly)
        assert len(self.by_id)==len(features)
        self.tree = STRtree(self.polygons)

    def resolve(self,lat,lon):
        indices = self.tree.query(Point(lon,lat),predicate='within')
        if len(indices)!=1:
            raise ValueError('Select a point inside one mapped Cambodian commune, away from boundaries.')
        return self.items[indices[0]]

    def boundary(self,uid):
        return mapping(self.polygons[self.by_id[uid]].simplify(.00025))
