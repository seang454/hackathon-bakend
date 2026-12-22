"""Run python3 predict_yield.py --province 2 --month 6 --area 2"""
import argparse
import csv
import json
import math
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parent

def provinces():
    with (ROOT/'data/external/prior_month_weather.csv').open() as f:
        return {int(r['PROVINCE_ID']):r['province'] for r in csv.DictReader(f)}

def predict(province, month, area, *, varieties=None, seeds=None, parcels=None,
            holding_area=None, land_uses=None):
    """Return kg/ha estimates for crop 101. Supply all five optional fields or none."""
    names = provinces()
    if province not in names or isinstance(province,bool):
        raise ValueError('Use a province code from 1 to 25.')
    if month not in range(1,13) or isinstance(month,bool):
        raise ValueError('Use a planting month from 1 to 12.')
    if not math.isfinite(area) or not .0045 <= area <= 44:
        raise ValueError('Planted area must be within the observed range of 0.0045 to 44 hectares.')
    row = dict(PROVINCE_ID=str(int(province)),S4_Q11=float(month),AREA_PLANTEDHA=float(area))
    extra = [varieties,seeds,parcels,holding_area,land_uses]
    if any(v is not None for v in extra):
        if any(v is None for v in extra):
            raise ValueError('Provide all five seed and land fields, or omit them all.')
        if not isinstance(seeds,str) or len(seeds)!=3 or set(seeds)-set('01') or seeds=='000':
            raise ValueError('Use three CAS seed indicators as a string, e.g. "001".')
        if varieties not in range(1,5) or parcels not in range(1,7) or land_uses not in range(1,6):
            raise ValueError('Use 1–4 varieties, 1–6 parcels and 1–5 land uses.')
        if not .01 <= holding_area <=45:
            raise ValueError('Use a holding area of 0.01 to 45 hectares.')
        row.update(S5_Q01=float(varieties),parcel_count=float(parcels),
                   holding_area_ha=float(holding_area),land_use_types=float(land_uses))
        row.update({f'S5_Q02__{i}':float(v) for i,v in enumerate(seeds,1)})
    env = dict(os.environ,DYLD_LIBRARY_PATH=str(ROOT/'.venv-compare/lib'),OMP_NUM_THREADS='2')
    result = subprocess.run([ROOT/'.venv-compare/bin/python',__file__,'--worker'],
                            input=json.dumps(row),text=True,stdout=subprocess.PIPE,env=env,check=True)
    return json.loads(result.stdout)

def worker():
    import joblib
    import pandas as pd
    from yield_features import engineer, planting_features
    d = pd.DataFrame([json.load(sys.stdin)])
    full = 'S5_Q01' in d
    x = engineer(d) if full else planting_features(d)
    def estimate(pipe):
        return float(pipe.predict(x[list(pipe.feature_names_in_)])[0])
    def model(name):
        return joblib.load(ROOT/f'models/crop101_{name}.joblib')
    result = {'XGBoost' if full else 'Planting-only XGBoost':estimate(model('final' if full else 'planting'))}
    if full:
        result['CatBoost'] = estimate(model('catboost'))
        bundle = model('intervals')
        center = estimate(bundle['model'])
        radius = next(r['radius'] for r in bundle['bands'] if r['target']==.9)
        result.update({'Interval model':center,'90% lower':max(0,center-radius),'90% upper':center+radius})
    print(json.dumps(result,allow_nan=False))

def main():
    ap = argparse.ArgumentParser(description='Crop 101 yield estimate in kg/ha. Omit arguments for prompts.')
    ap.add_argument('--province',type=int,help='CAS code 1–25')
    ap.add_argument('--month',type=int,help='Planting month 1–12')
    ap.add_argument('--area',type=float,help='Planted hectares')
    ap.add_argument('--varieties',type=int)
    ap.add_argument('--seeds',help='S5_Q02 indicators in order, e.g. 001')
    ap.add_argument('--parcels',type=int)
    ap.add_argument('--holding-area',type=float)
    ap.add_argument('--land-uses',type=int)
    args=ap.parse_args()
    try:
        if args.province is None:
            for k,v in provinces().items():
                print(f'{k:2}  {v}')
            args.province=int(input('Province code: '))
        if args.month is None:
            args.month=int(input('Planting month (1–12): '))
        if args.area is None:
            args.area=float(input('Planted hectares: '))
        estimates=predict(**vars(args))
    except (EOFError,ValueError) as err:
        ap.error(str(err))
    print(f'Crop 101 | {provinces()[args.province]} | Month {args.month} | {args.area:g} ha')
    for label,value in estimates.items():
        print(f'{label}: {value:,.0f} kg/ha ({value/1000:.2f} t/ha)')
    if args.seeds:
        print('The 90% bounds apply only to the separate interval model.')
    else:
        print('Average absolute error on the earlier test sample was 835 kg/ha.')
    if args.area<=.1:
        print('Caution: small plots had larger errors in earlier validation.')
    print('Research estimate for harvested crop 101. Future seasons remain uncertain.')

if __name__=='__main__':
    worker() if sys.argv[1:]==['--worker'] else main()
