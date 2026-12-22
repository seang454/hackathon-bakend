"""Optional weather refresh. Run from the project root. Uses only public boundaries and dates.
The cached data in data/external is sufficient for final_evaluation.py.
See notebook 09 for attribution and limitations. Revalidate the experiment after refreshing.
"""
from matplotlib.path import Path
import json,numpy as np,pandas as pd,subprocess
from urllib.parse import urlencode
def get(u):
    return subprocess.check_output(['curl','-fsSL','--max-time','90','--retry','2',u])

boundary_url='https://media.githubusercontent.com/media/wmgeolab/geoBoundaries/main/releaseData/gbOpen/KHM/ADM1/geoBoundaries-KHM-ADM1_simplified.geojson'
points=[]
for f in json.loads(get(boundary_url))['features']:
 p=f['properties']; g=f['geometry']; polys=g['coordinates'] if g['type']=='MultiPolygon' else [g['coordinates']]
 a=np.vstack([part[0] for part in polys])
 xx,yy=np.meshgrid(*[np.linspace(u,v,150) for u,v in zip(a.min(0),a.max(0))])
 pts=np.c_[xx.ravel(),yy.ravel()]
 keep=np.zeros(len(pts),dtype=bool)
 for part in polys:
    mask=Path(part[0]).contains_points(pts)
    for hole in part[1:]:mask &= ~Path(hole).contains_points(pts)
    keep|=mask
 pts=pts[keep];lon,lat=pts[np.argmin(((pts-pts.mean(axis=0))**2).sum(axis=1))]
 points.append((int(p['shapeISO'].split('-')[1]),p['shapeName'],round(lat,4),round(lon,4)))
points.sort()
assert [x[0] for x in points]==list(range(1,26))
url='https://archive-api.open-meteo.com/v1/archive?'+urlencode(dict(latitude=','.join(str(x[2]) for x in points),longitude=','.join(str(x[3]) for x in points),start_date='2022-11-01',end_date='2024-02-29',daily='temperature_2m_mean,precipitation_sum',models='era5',timezone='Asia/Phnom_Penh'),safe=',')

meta=json.loads(get('https://media.githubusercontent.com/media/wmgeolab/geoBoundaries/main/releaseData/gbOpen/KHM/ADM1/geoBoundaries-KHM-ADM1-metaData.json'))
print(meta,flush=True)
weather=json.loads(get(url))
assert len(weather)==25
rows=[]
for (code,name,lat,lon),w in zip(points,weather):
 assert abs(w['latitude']-lat)<.35 and abs(w['longitude']-lon)<.35
 d=pd.DataFrame(w['daily'])
 assert len(d)==486 and not d.isna().any().any()
 d['period']=pd.to_datetime(d.time).dt.to_period('M')+1
 for period,x in d.groupby('period'):
    rows.append([code,name,lat,lon,w['latitude'],w['longitude'],period.year,period.month,x.temperature_2m_mean.mean(),x.precipitation_sum.sum()])
pd.DataFrame(rows,columns=['PROVINCE_ID','province','lat','lon','grid_lat','grid_lon','S4_Q12','S4_Q11','prior_temp_c','prior_precip_mm']).to_csv('data/external/prior_month_weather.csv',index=False)
json.dump(dict(url=url,boundaries=meta),open('data/external/sources.json','w'),indent=2)
