"""Crop 101 evaluation. Run .venv/bin/python final_evaluation.py from project root."""
import json
import os
import subprocess
import sys
import numpy as np
import pandas as pd
from yield_features import ROOT, KEY, H, Y, SETS, CATEGORIES, engineer
from optimize_yield import GRID

OUT = ROOT/'reports/final'
P = 'PROVINCE_ID'
WX = ['prior_temp_c','prior_precip_mm']
BASE = SETS['expanded']
JOIN = [P,'S4_Q12','S4_Q11']

def run():
    env = dict(os.environ,DYLD_LIBRARY_PATH=str(ROOT/'.venv-compare/lib'),OMP_NUM_THREADS='2')
    subprocess.run([ROOT/'.venv-compare/bin/python',__file__,'--worker'],env=env,check=True)

def load():
    types = {c:str for c in KEY[:3]+[P]}
    a = pd.read_csv(ROOT/'data/processed/crop101.csv',dtype=types)
    w = pd.read_csv(ROOT/'data/external/prior_month_weather.csv',dtype={P:str})
    a = a.merge(w,on=JOIN,how='left',validate='many_to_one')
    assert a[WX].notna().all().all() and a.weight.gt(0).all()
    assert a.groupby(H).weight.nunique().eq(1).all()
    np.testing.assert_allclose(a[Y],a.PRODUCTION/a.AREA_HARVESTEDHA)
    dates = pd.read_stata(ROOT/'data/raw/S4_HARVESTED.dta',columns=KEY+['S4_Q15'],convert_categoricals=False)
    dates = dates[dates.S4_CROP__id=='101']
    a = a.merge(dates,on=KEY,validate='one_to_one',how='left')
    assert a.S4_Q15.notna().all()
    folds = pd.read_csv(ROOT/'data/processed/crop101_train_features.csv',dtype=types,usecols=KEY+['fold'])
    a = a.merge(folds,on=KEY,validate='one_to_one',how='left')
    ids = pd.read_csv(ROOT/'reports/combined_predictions.csv',dtype=types,usecols=KEY)
    assert len(a)==11450 and len(folds)==a.fold.count()==9161
    assert len(a[a.fold.isna()].merge(ids,on=KEY,validate='one_to_one'))==len(ids)==2289
    x = engineer(a)
    for col in x:
        a[col]=x[col]
    return a

def score(d,p):
    diff = np.asarray(p)-d[Y].to_numpy()
    return dict(rows=len(d),holdings=d[H].nunique(),MAE=np.abs(diff).mean(),
            RMSE=np.sqrt(np.mean(diff**2)),R2=1-np.sum(diff**2)/np.sum((d[Y]-d[Y].mean())**2),
            bias=diff.mean(),weighted_MAE=np.average(abs(diff),weights=d.weight),
            within_1000=(abs(diff)<=1000).mean())

def weighted(d):
    return pd.Series(dict(harvests=len(d),holdings=d[H].nunique(),
            mean_harvest=d[Y].mean(),weighted_mean_harvest=np.average(d[Y],weights=d.weight),
            yield_ratio=d.PRODUCTION.sum()/d.AREA_HARVESTEDHA.sum(),
            weighted_ratio=(d.weight*d.PRODUCTION).sum()/(d.weight*d.AREA_HARVESTEDHA).sum()))

def worker():
    import joblib
    from sklearn.compose import ColumnTransformer
    from sklearn.preprocessing import OneHotEncoder
    from sklearn.impute import SimpleImputer
    from sklearn.pipeline import make_pipeline
    from sklearn.ensemble import RandomForestRegressor
    from sklearn.model_selection import GroupShuffleSplit
    from catboost import CatBoostRegressor
    from xgboost import XGBRegressor
    OUT.mkdir(exist_ok=True,parents=True)
    a=load()
    dev,test=a[a.fold.notna()],a[a.fold.isna()]
    assert set(dev[H]).isdisjoint(test[H])
    def fit(d,cols,family='XGBoost'):
        enc=ColumnTransformer([
            ('cat',OneHotEncoder(handle_unknown='ignore'),[c for c in cols if c in CATEGORIES]),
            ('num',SimpleImputer(strategy='median',add_indicator=True),[c for c in cols if c not in CATEGORIES])
            ],sparse_threshold=1.0)
        if family=='CatBoost':
            model=CatBoostRegressor(random_seed=42,thread_count=2,verbose=False,allow_writing_files=False,**GRID[family]['robust'])
        elif family=='Forest':
            model=RandomForestRegressor(random_state=42,n_jobs=2,**GRID[family]['smaller_leaf'])
        else:
            model=XGBRegressor(random_state=42,n_jobs=2,**GRID['XGBoost']['robust'])
        return make_pipeline(enc,model).fit(d[cols],d[Y])

    # 07. Separate interval model. Score the maximum absolute error per calibration holding.
    it,ic=next(GroupShuffleSplit(n_splits=1,test_size=.2,random_state=73).split(dev,groups=dev[H]))
    t,c=dev.iloc[it],dev.iloc[ic]
    assert set(t[H]).isdisjoint(c[H])
    pipe=fit(t,BASE)
    cal=(c[Y]-pipe.predict(c[BASE])).abs().groupby(c[H]).max()
    iv=test[KEY+[P,'province',Y]].copy()
    iv['point']=pipe.predict(test[BASE]).astype(float)
    bands=[]
    for pct in [80,90,95]:
        rank=int(np.ceil((len(cal)+1)*pct/100))
        q=float(np.sort(cal)[rank-1])
        low=(iv.point-q).clip(lower=0)
        high=iv.point+q
        hit=iv[Y].between(low,high)
        iv[f'lower_{pct}'],iv[f'upper_{pct}'],iv[f'covered_{pct}']=low,high,hit
        bands.append(dict(target=pct/100,rank=rank,radius=q,average_width=(high-low).mean(),
            holding_coverage=hit.groupby(iv[H]).all().mean(),harvest_coverage=hit.mean(),
            fit_holdings=t[H].nunique(),calibration_holdings=len(cal),test_holdings=test[H].nunique()))
    pd.DataFrame(bands).to_csv(OUT/'coverage.csv',index=False)
    iv.to_csv(OUT/'intervals.csv',index=False)
    iv.groupby(['province',H]).covered_90.all().groupby(level=0).agg(['size','mean']).to_csv(OUT/'province_coverage.csv')
    joblib.dump(dict(model=pipe,bands=bands,features=BASE),ROOT/'models/crop101_intervals.joblib')
    # 08. Estimate from observed production and hectares, not forecasts.
    regions = [dict(province=k,**weighted(b)) for k,b in a.groupby('province')]
    pd.DataFrame([dict(province='All',**weighted(a)),*regions]).to_csv(OUT/'weighted_yield.csv',index=False)
    print('Coverage',bands[1],'\nYield',weighted(a).to_dict(),flush=True)
    # 09. Compare on exactly the same development rows, with fixed hyperparameters.
    wxrows=[]
    for split,scheme in [('fold','holding'),(P,'province')]:
        ref=pd.read_csv(ROOT/('reports/geographic/new_'+scheme+'_predictions.csv'),dtype={k:str for k in KEY[:3]})
        joined=dev.merge(ref[KEY+['full']],on=KEY,validate='one_to_one')
        assert len(joined)==len(dev)
        pred=pd.Series(index=joined.index,dtype=float)
        for k,b in joined.groupby(split):
            train=joined[joined[split]!=k]
            assert set(train[H]).isdisjoint(b[H])
            pred.loc[b.index]=fit(train,BASE+WX).predict(b[BASE+WX])
        assert pred.notna().all()
        for name,values in [('original',joined.full),('weather',pred)]:
            wxrows.append(dict(split=scheme,features=name,**score(joined,values)))
        joined[KEY+[P,'fold',Y,'full']].assign(weather=pred).to_csv(OUT/f'weather_{scheme}.csv',index=False)
    wx=pd.DataFrame(wxrows)
    wx.to_csv(OUT/'weather_validation.csv',index=False)
    print(wx[['split','features','MAE','R2']],flush=True)
    piv=wx.pivot(index='split',columns='features',values='MAE')
    use_weather=bool((piv.weather<piv.original).all())
    cols=BASE+WX if use_weather else BASE
    # 10. Preserve the preselected family. Test targets do not select a winner.
    final=fit(dev,cols) if use_weather else joblib.load(ROOT/'models/nested101_candidate.joblib')
    out=test[KEY+[P,'province','weight',Y]].copy()
    out['median']=dev[Y].median()
    simple=fit(dev,SETS['planting_only'])
    joblib.dump(simple,ROOT/'models/crop101_planting.joblib')
    out['planting_only']=simple.predict(test[SETS['planting_only']])
    for family in ['Forest','CatBoost']:
        challenger=fit(dev,cols,family)
        out[family]=challenger.predict(test[cols])
        if family=='CatBoost':
            path=ROOT/'models/crop101_catboost.joblib'
            joblib.dump(challenger,path)
            np.testing.assert_allclose(joblib.load(path).predict(test[cols]),out[family])
    out['XGBoost']=final.predict(test[cols])
    out['interval_center']=iv.point
    scores=pd.DataFrame([dict(model=name,**score(test,out[name])) for name in
             ['median','planting_only','Forest','CatBoost','XGBoost','interval_center']])
    scores.to_csv(OUT/'model_scores.csv',index=False)
    out.to_csv(OUT/'test_predictions.csv',index=False)
    print(scores.round(3).to_string(index=False))
    # Same survey stress test. Require completed harvests before the cut and separate holdings.
    future=a[a.S4_Q12==2024]
    past=a[(a.S4_Q15<2024)&~a[H].isin(future[H])]
    assert set(future[H]).isdisjoint(past[H]) and len(future)>0
    temporal=[]
    for name,fields in [('median',[]),('planting_only',SETS['planting_only']),('expanded',cols)]:
        pred=fit(past,fields).predict(future[fields]) if fields else np.repeat(past[Y].median(),len(future))
        temporal.append(dict(model=name,training_rows=len(past),**score(future,pred)))
    pd.DataFrame(temporal).to_csv(OUT/'time_check.csv',index=False)
    config=dict(family='XGBoost',features=cols,weather=use_weather,fit_rows=len(dev),
                fit_holdings=dev[H].nunique(),parameters=GRID['XGBoost']['robust'])
    (OUT/'model.json').write_text(json.dumps(config,indent=2))
    for tag,model,fields,expected in [('final',final,cols,out.XGBoost),('intervals',pipe,BASE,iv.point)]:
        path=ROOT/f'models/crop101_{tag}.joblib'
        if tag=='final':
            joblib.dump(model,path)
        restored=joblib.load(path)
        if tag=='intervals':
            restored=restored['model']
        np.testing.assert_allclose(restored.predict(test[fields]),expected)
    print('Verified saved models',config)

if __name__=='__main__':
    worker() if '--worker' in sys.argv else run()
