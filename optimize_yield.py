"""Nested holding-level validation. Launch via .venv/bin/python optimize_yield.py."""
import os
import sys
import subprocess
import json
import numpy as np
import pandas as pd
from yield_features import ROOT, H, KEY, Y, CATEGORIES, SETS, prepare

OUT = ROOT/'reports/optimization'
GRID = {
    'XGBoost': {
        'prior': dict(n_estimators=200,max_depth=4,learning_rate=.06),
        'smooth': dict(n_estimators=320,max_depth=3,learning_rate=.05,min_child_weight=12,reg_lambda=5),
        'robust': dict(n_estimators=240,max_depth=5,learning_rate=.06,min_child_weight=10,
                       reg_lambda=4,objective='reg:absoluteerror')},
    'CatBoost': {
        'prior': dict(iterations=200,depth=6,learning_rate=.06),
        'smooth': dict(iterations=320,depth=5,learning_rate=.05,l2_leaf_reg=8),
        'robust': dict(iterations=280,depth=6,learning_rate=.06,l2_leaf_reg=5,loss_function='MAE')},
    'Forest': {
        'prior': dict(n_estimators=100,min_samples_leaf=25),
        'smaller_leaf': dict(n_estimators=100,min_samples_leaf=10,max_features=.65),
        'larger_leaf': dict(n_estimators=100,min_samples_leaf=40,max_features=.85)}
}

def run():
    prepare()
    env = dict(os.environ, DYLD_LIBRARY_PATH=str(ROOT/'.venv-compare/lib'), OMP_NUM_THREADS='2')
    subprocess.run([ROOT/'.venv-compare/bin/python','-u',__file__,'--worker'],env=env,check=True)

def worker():
    import joblib
    from sklearn.model_selection import GroupKFold
    from sklearn.compose import ColumnTransformer
    from sklearn.preprocessing import OneHotEncoder
    from sklearn.impute import SimpleImputer
    from sklearn.ensemble import RandomForestRegressor
    from sklearn.pipeline import make_pipeline
    from sklearn.metrics import mean_absolute_error as mae, root_mean_squared_error, r2_score
    from catboost import CatBoostRegressor
    from xgboost import XGBRegressor
    OUT.mkdir(parents=True,exist_ok=True)
    d = pd.read_csv(ROOT/'data/processed/crop101_train_features.csv',
                    dtype={'seed_pattern':str,'PROVINCE_ID':str})
    assert d.groupby(H).fold.nunique().max()==1 and set(d.fold)==set(range(1,6))
    def build(family,setting):
        kw = GRID[family][setting]
        if family=='XGBoost':
            return XGBRegressor(n_jobs=2,random_state=42,**kw)
        if family=='CatBoost':
            return CatBoostRegressor(thread_count=2,random_seed=42,verbose=False,allow_writing_files=False,**kw)
        return RandomForestRegressor(n_jobs=2,random_state=42,**kw)

    def encoder(cols):
        return ColumnTransformer([
            ('cat',OneHotEncoder(handle_unknown='ignore'),[c for c in cols if c in CATEGORIES]),
            ('num',SimpleImputer(strategy='median',add_indicator=True),[c for c in cols if c not in CATEGORIES])
        ],sparse_threshold=1.0)

    cols = SETS['expanded']
    search, rows = [], []
    preds = d[KEY+['fold',Y]].copy()
    def tune(a,outer):
        gkf = GroupKFold(3)
        for i,(tr,va) in enumerate(gkf.split(a,groups=a[H]),1):
            t,v = a.iloc[tr],a.iloc[va]
            assert set(t[H]).isdisjoint(v[H])
            prep = encoder(cols)
            X,V = prep.fit_transform(t[cols]),prep.transform(v[cols])
            for fam, candidates in GRID.items():
                for setting in candidates:
                    model = build(fam,setting).fit(X,t[Y])
                    search.append(dict(outer=outer,inner=i,family=fam,setting=setting,
                                       MAE=mae(v[Y],model.predict(V))))
        scores = pd.DataFrame(search).query('outer == @outer')
        return scores.groupby(['family','setting'],as_index=False).MAE.mean().sort_values('MAE')

    for fold in range(1,6):
        a,b = d[d.fold!=fold],d[d.fold==fold]
        assert set(a[H]).isdisjoint(b[H])
        ranks = tune(a,fold)
        print('Outer fold',fold,'inner winner',ranks.iloc[0].to_dict(),flush=True)
        def record(label,fam,setting,yp,train_mae):
            preds.loc[b.index,label] = np.asarray(yp,dtype=float)
            rows.append(dict(fold=fold,method=label,family=fam,setting=setting,
                train_MAE=train_mae,MAE=mae(b[Y],yp),RMSE=root_mean_squared_error(b[Y],yp),
                R2=r2_score(b[Y],yp)))
        for fam in GRID:
            best = ranks[ranks.family==fam].iloc[0].setting
            for setting in dict.fromkeys(['prior',best]):
                pipe = make_pipeline(encoder(cols),build(fam,setting)).fit(a[cols],a[Y])
                yp = pipe.predict(b[cols])
                err = mae(a[Y],pipe.predict(a[cols]))
                if setting=='prior':
                    record(fam+'_fixed',fam,setting,yp,err)
                if setting==best:
                    record(fam+'_tuned',fam,setting,yp,err)
                    if fam==ranks.iloc[0].family:
                        record('Inner_selection',fam,setting,yp,err)
        simple = SETS['planting_only']
        pipe = make_pipeline(encoder(simple),build('XGBoost','prior')).fit(a[simple],a[Y])
        record('Planting_only','XGBoost','prior',pipe.predict(b[simple]),mae(a[Y],pipe.predict(a[simple])))
    assert not preds.isna().any().any()
    results = pd.DataFrame(rows)
    results.to_csv(OUT/'outer_folds.csv',index=False)
    preds.to_csv(OUT/'predictions.csv',index=False)
    summary = results.groupby('method').agg(MAE=('MAE','mean'),fold_sd=('MAE','std'),
               RMSE=('RMSE','mean'),R2=('R2','mean'),train_MAE=('train_MAE','mean')).sort_values('MAE')
    summary.to_csv(OUT/'summary.csv')
    print(summary.round(3))
    # Repeat the same selection procedure on all development holdings to fit a candidate.
    final = tune(d,0)
    final.to_csv(OUT/'final_search.csv',index=False)
    pd.DataFrame(search).to_csv(OUT/'inner_folds.csv',index=False)
    winner = final.iloc[0]
    model = make_pipeline(encoder(cols),build(winner.family,winner.setting)).fit(d[cols],d[Y])
    path = ROOT/'models/nested101_candidate.joblib'
    joblib.dump(model,path)
    np.testing.assert_allclose(joblib.load(path).predict(d[cols][:30]),model.predict(d[cols][:30]))
    (OUT/'candidate.json').write_text(json.dumps(dict(family=winner.family,setting=winner.setting,
        parameters=GRID[winner.family][winner.setting],features=cols,rows=len(d),holdings=d[H].nunique()),indent=2))
    print(winner.to_dict())

if __name__=='__main__':
    worker() if '--worker' in sys.argv else run()
