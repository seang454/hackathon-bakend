"""Evaluate the fixed crop 101 specification on new provinces and new holdings."""
import json
import os
import subprocess
import sys

import numpy as np
import pandas as pd
from yield_features import ROOT, KEY, H, Y, SETS, CATEGORIES

OUT = ROOT/'reports/geographic'
P = 'PROVINCE_ID'
METHODS = ['full', 'without_province', 'training_median']

def run():
    env = dict(os.environ, DYLD_LIBRARY_PATH=str(ROOT/'.venv-compare/lib'), OMP_NUM_THREADS='2')
    subprocess.run([ROOT/'.venv-compare/bin/python',__file__,'--worker'],check=True,env=env)

def metrics(a, method):
    diff = a[method] - a[Y]
    total = ((a[Y]-a[Y].mean())**2).sum()
    return dict(harvests=len(a), holdings=a[H].nunique(), actual=a[Y].mean(),
                predicted=a[method].mean(), bias=diff.mean(), MAE=diff.abs().mean(),
                RMSE=np.sqrt((diff**2).mean()), R2=1-(diff**2).sum()/total if total else np.nan)

def worker():
    from sklearn.compose import ColumnTransformer
    from sklearn.preprocessing import OneHotEncoder
    from sklearn.impute import SimpleImputer
    from sklearn.pipeline import make_pipeline
    from xgboost import XGBRegressor
    spec = json.loads((ROOT/'reports/optimization/candidate.json').read_text())
    assert spec['family']=='XGBoost' and spec['features']==SETS['expanded']
    d = pd.read_csv(ROOT/'data/processed/crop101_train_features.csv',dtype={P:str,'seed_pattern':str})
    old = pd.read_csv(ROOT/'reports/combined_predictions.csv',usecols=[H])
    assert set(d[H]).isdisjoint(old[H]) and not d.duplicated(KEY).any()
    assert d[P].notna().all() and d.groupby(H)[[P,'fold']].nunique().eq(1).all().all()
    assert d[P].nunique()==25 and len(d)==spec['rows']
    columns = [spec['features'],[c for c in spec['features'] if c not in [P,'province_quarter']]]
    OUT.mkdir(exist_ok=True,parents=True)
    summaries, tables = [], []
    for scheme, split in [('new_province',P),('new_holding','fold')]:
        result = d[KEY+[P,Y,'fold']].copy()
        for value,b in d.groupby(split):
            a = d[d[split]!=value]
            assert set(b[H]).isdisjoint(a[H])
            if split==P:
                assert set(b[P]).isdisjoint(a[P])
                assert set(b.province_quarter).isdisjoint(a.province_quarter)
            else:
                assert set(b[P])<=set(a[P])
            result.loc[b.index,'training_median'] = a[Y].median()
            for name,cols in zip(METHODS,columns):
                pre = ColumnTransformer([
                    ('cat',OneHotEncoder(handle_unknown='ignore'),[c for c in cols if c in CATEGORIES]),
                    ('num',SimpleImputer(strategy='median',add_indicator=True),[c for c in cols if c not in CATEGORIES])
                    ],sparse_threshold=1.0)
                pipe = make_pipeline(pre,XGBRegressor(random_state=42,n_jobs=2,**spec['parameters']))
                pipe.fit(a[cols],a[Y])
                result.loc[b.index,name] = pipe.predict(b[cols]).astype(float)
        assert np.isfinite(result[METHODS]).all().all()
        result.to_csv(OUT/f'{scheme}_predictions.csv',index=False)
        for method in METHODS:
            rows = [dict(scheme=scheme,province=int(k),method=method,**metrics(group,method))
                    for k,group in result.groupby(P)]
            tables.extend(rows)
            summaries.append(dict(scheme=scheme,method=method,**metrics(result,method),
                                  equal_province_MAE=np.mean([r['MAE'] for r in rows])))
    pd.DataFrame(tables).sort_values(['scheme','province','method']).to_csv(OUT/'province_metrics.csv',index=False)
    summary = pd.DataFrame(summaries)
    summary.to_csv(OUT/'summary.csv',index=False)
    print(summary[['scheme','method','bias','MAE','RMSE','R2','equal_province_MAE']].round(3).to_string(index=False))

if __name__=='__main__':
    worker() if '--worker' in sys.argv else run()
