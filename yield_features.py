"""Deterministic features for crop 101. No fitting or yield-based transformations."""
from pathlib import Path
import numpy as np
import pandas as pd
from sklearn.model_selection import GroupShuffleSplit, GroupKFold

ROOT = Path(__file__).resolve().parent
OUT = ROOT / 'reports/features'
H, Y = 'holding_id', 'yield_kg_ha'
KEY = [H, 'S4_CROP__id', 'S4_PARCELHOMELOT__id', 'S4_HARVESTED__id']
BASE = ['PROVINCE_ID', 'S4_Q11', 'AREA_PLANTEDHA']
SEED = ['S5_Q02__1', 'S5_Q02__2', 'S5_Q02__3']
ORIGINAL = BASE + ['S5_Q01', *SEED, 'parcel_count', 'holding_area_ha', 'land_use_types']
CALENDAR = ['month_sin', 'month_cos', 'quarter', 'province_quarter', 'log_planted_ha']
EXTRA = ['mean_parcel_ha', 'seed_pattern']
CATEGORIES = ['PROVINCE_ID', 'S4_Q11', 'quarter', 'province_quarter', 'seed_pattern']
SETS = {'original': ORIGINAL, 'calendar': ORIGINAL + CALENDAR,
        'expanded': ORIGINAL + CALENDAR + EXTRA, 'planting_only': BASE + CALENDAR}

def planting_features(data):
    x = data[BASE].copy()
    month = x.S4_Q11
    if not month.isin(range(1, 13)).all() or not x.AREA_PLANTEDHA.gt(0).all():
        raise ValueError('Check planting month and area')
    angle = (month - 1) * (2 * np.pi / 12)
    x['month_sin'], x['month_cos'] = np.sin(angle), np.cos(angle)
    x['quarter'] = (month.astype(int)-1)//3 + 1
    x['province_quarter'] = x.PROVINCE_ID.astype(str) + '_Q' + x.quarter.astype(str)
    x['log_planted_ha'] = np.log1p(x.AREA_PLANTEDHA)
    return x

def engineer(data):
    x = data[ORIGINAL].copy()
    x[CALENDAR] = planting_features(data)[CALENDAR]
    x['mean_parcel_ha'] = x.holding_area_ha / x.parcel_count.where(x.parcel_count > 0)
    if not x[SEED].isin([0,1]).all().all():
        raise ValueError('Expected complete binary responses to S5_Q02')
    x['seed_pattern'] = x[SEED].astype(int).astype(str).agg(''.join, axis=1)
    return x

def prepare():
    OUT.mkdir(exist_ok=True, parents=True)
    d = pd.read_csv(ROOT/'data/processed/crop101.csv', dtype={k:str for k in KEY[:3]+['PROVINCE_ID']})
    assert not d.duplicated(KEY).any() and d['S4_CROP__id'].eq('101').all()
    tr, te = next(GroupShuffleSplit(n_splits=1, test_size=.2, random_state=42).split(d, groups=d[H]))
    ids = pd.read_csv(ROOT/'reports/combined_predictions.csv', usecols=KEY, dtype={k:str for k in KEY[:3]})
    assert set(d.iloc[te][H]) == set(ids[H]) and set(d.iloc[tr][H]).isdisjoint(ids[H])
    a = d.iloc[tr].reset_index(drop=True)
    table = pd.concat([a[KEY],engineer(a),a[[Y]]],axis=1)
    table['fold'] = 0
    for i, (_, val) in enumerate(GroupKFold(5).split(a, groups=a[H]),1):
        table.loc[val,'fold'] = i
    assert table.fold.min()==1 and table.groupby(H).fold.nunique().max()==1
    table.to_csv(ROOT/'data/processed/crop101_train_features.csv',index=False)
    return table
