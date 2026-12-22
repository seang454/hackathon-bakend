"""Run with .venv/bin/python compare_yield.py from the project root."""
import os
import subprocess
import sys
import pandas as pd
from yield_features import ROOT, OUT, H, Y, KEY, CATEGORIES, SETS, prepare

def compare():
    env = os.environ.copy()
    env['DYLD_LIBRARY_PATH'] = str(ROOT/'.venv-compare/lib')
    env['OMP_NUM_THREADS'] = '2'
    subprocess.run([ROOT/'.venv-compare/bin/python',__file__,'--worker'],env=env,check=True)
    return pd.read_csv(OUT/'comparison.csv')

def worker():
    from sklearn.compose import ColumnTransformer
    from sklearn.impute import SimpleImputer
    from sklearn.preprocessing import OneHotEncoder
    from sklearn.ensemble import RandomForestRegressor
    from sklearn.linear_model import LinearRegression
    from sklearn.metrics import mean_absolute_error, root_mean_squared_error, r2_score
    from xgboost import XGBRegressor
    from catboost import CatBoostRegressor
    d = pd.read_csv(ROOT/'data/processed/crop101_train_features.csv',
                    dtype={'seed_pattern':str,'PROVINCE_ID':str})
    assert d.groupby(H).fold.nunique().max()==1
    results = []
    oof = d[KEY+[Y,'fold']].copy()
    for name, cols in SETS.items():
        cats = [c for c in cols if c in CATEGORIES]
        numeric = [c for c in cols if c not in cats]
        for f in range(1,6):
            valid = d.fold.eq(f)
            train, val = d.loc[~valid], d.loc[valid]
            prep = ColumnTransformer([('cat',OneHotEncoder(handle_unknown='ignore'),cats),
                                      ('num',SimpleImputer(strategy='median',add_indicator=True),numeric)],
                                      sparse_threshold=1.0)
            X = prep.fit_transform(train[cols])
            V = prep.transform(val[cols])
            models = {
                'Linear':LinearRegression(),
                'Forest':RandomForestRegressor(n_estimators=100,min_samples_leaf=25,n_jobs=2,random_state=42),
                'XGBoost':XGBRegressor(n_estimators=200,max_depth=4,learning_rate=.06,n_jobs=2,random_state=42),
                'CatBoost':CatBoostRegressor(iterations=200,depth=6,learning_rate=.06,thread_count=2,
                                              random_seed=42,verbose=False,allow_writing_files=False)}
            for label, model in models.items():
                pred = model.fit(X,train[Y]).predict(V)
                oof.loc[valid,label+'_'+name] = pred
                results.append(dict(features=name,model=label,fold=f,
                    MAE=mean_absolute_error(val[Y],pred),RMSE=root_mean_squared_error(val[Y],pred),
                    R2=r2_score(val[Y],pred)))
    assert not oof.isna().any().any()
    oof.to_csv(OUT/'validation_predictions.csv',index=False)
    scores = pd.DataFrame(results)
    scores.to_csv(OUT/'folds.csv',index=False)
    summary = scores.groupby(['model','features']).agg(MAE=('MAE','mean'),fold_sd=('MAE','std'),
               RMSE=('RMSE','mean'),R2=('R2','mean')).sort_values('MAE')
    summary.to_csv(OUT/'comparison.csv')

if __name__=='__main__':
    if '--worker' in sys.argv:
        worker()
    else:
        prepare()
        print(compare().round(3))
