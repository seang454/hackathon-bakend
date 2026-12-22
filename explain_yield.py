"""TreeSHAP and grouped permutation diagnostics for the fitted crop 101 candidate."""
import os
import sys
import subprocess
import json
import numpy as np
import pandas as pd
from yield_features import ROOT, KEY, H, Y, SETS, SEED, engineer

OUT = ROOT / 'reports/shap'
BLOCKS = {'Province':['PROVINCE_ID'], 'Planting month':['S4_Q11'],
          'Planted area':['AREA_PLANTEDHA'], 'Seed':['S5_Q01', *SEED],
          'Land':['parcel_count','holding_area_ha','land_use_types']}
GROUPS = {**BLOCKS, 'Province × quarter':['province_quarter']}
GROUPS['Planting month'] = ['S4_Q11','month_cos','month_sin','quarter']
GROUPS['Planted area'] = ['AREA_PLANTEDHA','log_planted_ha']
GROUPS['Land'] = [*BLOCKS['Land'],'mean_parcel_ha']
GROUPS['Seed'] = [*BLOCKS['Seed'],'seed_pattern']

def run():
    env = dict(os.environ,DYLD_LIBRARY_PATH=str(ROOT/'.venv-compare/lib'),OMP_NUM_THREADS='2')
    subprocess.run([ROOT/'.venv-compare/bin/python',__file__,'--worker'],env=env,check=True)

def data():
    types = {c:str for c in KEY[:3]+['PROVINCE_ID']}
    d = pd.read_csv(ROOT/'data/processed/crop101.csv',dtype=types)
    ids = pd.read_csv(ROOT/'reports/combined_predictions.csv',dtype=types,usecols=KEY)
    train = pd.read_csv(ROOT/'data/processed/crop101_train_features.csv',usecols=[H])
    test = ids.merge(d,on=KEY,validate='one_to_one')
    assert len(test)==len(ids)==2289 and set(test[H]).isdisjoint(train[H])
    return test

def worker():
    import joblib
    import xgboost as xgb
    OUT.mkdir(exist_ok=True,parents=True)
    d = data()
    pipe = joblib.load(ROOT/'models/nested101_candidate.joblib')
    X = engineer(d)[SETS['expanded']]
    assert list(pipe.feature_names_in_) == list(X)
    forecast = pipe.predict(X).astype(float)
    mae = np.abs(d[Y]-forecast).mean()
    # Preserve sparse missing-value semantics used in fitting.
    mat = pipe[0].transform(X)
    booster = pipe[1].get_booster()
    phi = booster.predict(xgb.DMatrix(mat,nthread=2),pred_contribs=True,
                          approx_contribs=False).astype(float)
    names = pipe[0].get_feature_names_out()
    assert phi.shape == (len(X),len(names)+1)
    encoded = pd.DataFrame(phi[:,:-1],columns=names)
    values = pd.DataFrame(0.,index=d.index,columns=X.columns)
    for name in names:
        kind,field = name.split('__',1)
        if kind=='cat':
            match = [c for c in pipe[0].transformers_[0][2] if field.startswith(c+'_')]
            assert len(match)==1
            field = match[0]
        else:
            field = field.removeprefix('missingindicator_')
        assert field in values
        values[field] += encoded[name]
    grouped = pd.DataFrame({k:values[cols].sum(axis=1) for k,cols in GROUPS.items()})
    assert sorted(sum(GROUPS.values(),[])) == sorted(X.columns)
    error = np.abs(phi[:,-1]+grouped.sum(axis=1)-forecast)
    assert error.max() < .05
    result = d[KEY+[Y]].assign(prediction=forecast,base=phi[:,-1],
                       residual=d[Y]-forecast,absolute_error=np.abs(d[Y]-forecast))
    pd.concat([result,grouped],axis=1).to_csv(OUT/'harvest_explanations.csv',index=False)
    pd.concat([d[KEY],values],axis=1).to_csv(OUT/'feature_contributions.csv',index=False)
    for name,table in [('feature',values),('group',grouped)]:
        table.abs().mean().sort_values(ascending=False).rename('mean_absolute_shap').to_csv(
            OUT/f'{name}_importance.csv',index_label=name)
    print('MAE',mae,'base',phi[0,-1],'max discrepancy',error.max(),flush=True)
    rng = np.random.default_rng(42)
    records = []
    for block,cols in BLOCKS.items():
        by_farm = block in ['Land','Seed','Province']
        if by_farm:
            assert d.groupby(H)[cols].nunique(dropna=False).max().max()<=1
            donors = d.drop_duplicates(H).set_index(H)[cols]
        else:
            donors = d[cols]
        for i in range(20):
            shuffled = d.copy()
            draws = donors.iloc[rng.permutation(len(donors))].copy()
            draws.index = donors.index
            if by_farm:
                draws = draws.loc[d[H]]
            for c in cols:
                shuffled[c] = draws[c].to_numpy()
            pred = pipe.predict(engineer(shuffled)[list(X)])
            records.append([block,i+1,np.abs(d[Y]-pred).mean()-mae])
    perms = pd.DataFrame(records,columns=['group','repeat','MAE_increase'])
    perms.to_csv(OUT/'permutations.csv',index=False)
    perms.groupby('group').MAE_increase.agg(['mean','std']).sort_values('mean',ascending=False).to_csv(OUT/'permutation_importance.csv')
    (OUT/'checks.json').write_text(json.dumps(dict(harvests=len(d),holdings=d[H].nunique(),
        max_discrepancy=float(error.max()),MAE=float(mae),base=float(phi[0,-1])),indent=2))

if __name__=='__main__':
    worker() if '--worker' in sys.argv else run()
