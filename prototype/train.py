"""Train independent four-source pipelines and evaluate by holding."""
from datetime import date
import json
import joblib
import pandas as pd
from sklearn.compose import ColumnTransformer
from sklearn.preprocessing import OneHotEncoder
from sklearn.pipeline import make_pipeline
from sklearn.metrics import mean_absolute_error
from xgboost import XGBRegressor
from optimize_yield import GRID
from yield_features import ROOT, KEY, H, Y, CATEGORIES
from .features import DATA, INPUTS, frame, profile, tables

from sklearn.model_selection import GroupShuffleSplit
from .environment import provincial
from .features import AREA_LIMITS


def split(raw, crop):
    if crop == '101':
        d = pd.read_csv(ROOT/'data/processed/crop101.csv')
        dev = pd.read_csv(ROOT/'data/processed/crop101_train_features.csv',usecols=KEY)
        d = d.merge(dev.assign(development=True),on=KEY,how='left',validate='one_to_one')
        return d, d.development.notna()
    d = raw.loc[raw.S4_CROP__id == crop].reset_index(drop=True)
    if d.duplicated(KEY).any() or not d.AREA_HARVESTEDHA.gt(0).all() or not d.PRODUCTION.ge(0).all():
        raise ValueError(f'Check harvest records for {crop}')
    d[Y] = d.PRODUCTION / d.AREA_HARVESTEDHA
    splitter = GroupShuffleSplit(n_splits=1,test_size=.2,random_state=42)
    train, _ = next(splitter.split(d,groups=d[H]))
    return d, d.index.isin(train)


def fit(raw, crop):
    d, tr = split(raw, crop)
    assert set(d[tr][H]).isdisjoint(d[~tr][H])
    assert d.AREA_PLANTEDHA.between(*AREA_LIMITS[crop]).all()
    soil,climate = tables()
    values = {}
    for p,y,m in d[['PROVINCE_ID','S4_Q12','S4_Q11']].drop_duplicates().values:
        values[p,y,m]=profile(soil,climate,p,date(int(y),int(m),1))[1]
    x = frame([{**row,**values[row['PROVINCE_ID'],row['S4_Q12'],row['S4_Q11']]}
               for row in d[['PROVINCE_ID','S4_Q12','S4_Q11','AREA_PLANTEDHA']].to_dict('records')])
    enc=ColumnTransformer([('cat',OneHotEncoder(handle_unknown='ignore'),[c for c in INPUTS if c in CATEGORIES])],
                          remainder='passthrough',sparse_threshold=1.0)
    model=make_pipeline(enc,XGBRegressor(random_state=42,n_jobs=2,**GRID['XGBoost']['robust']))
    path = ROOT/f'models/crop{crop}_four_source.joblib'
    if crop == '101' and path.exists():
        model = joblib.load(path)
    else:
        model.fit(x[tr],d.loc[tr,Y])
        joblib.dump(model,path)
    test = d.loc[~tr]
    planned = {(p,m): provincial(p,date(2025,int(m),1))['inputs']
               for p,m in test[['PROVINCE_ID','S4_Q11']].drop_duplicates().values}
    scenario = frame([{**row, **planned[row['PROVINCE_ID'],row['S4_Q11']]}
                      for row in test[['PROVINCE_ID','S4_Q11','AREA_PLANTEDHA']].to_dict('records')])
    scores = dict(rows=int(tr.sum()), evaluation_rows=len(test),
                  mae=float(mean_absolute_error(test[Y],model.predict(x[~tr]))),
                  planning_mae=float(mean_absolute_error(test[Y],model.predict(scenario))),
                  median_mae=float((test[Y]-d.loc[tr,Y].median()).abs().mean()))
    print(crop,scores)
    return scores


def main():
    raw = pd.read_stata(ROOT/'data/raw/S4_HARVESTED.dta',convert_categoricals=False)
    results = {crop: fit(raw,crop) for crop in AREA_LIMITS}
    (DATA/'crop_evaluation.json').write_text(json.dumps(results,indent=2))
    (DATA/'evaluation.json').write_text(json.dumps({**results['101'],'features':INPUTS},indent=2))

if __name__=='__main__':
    main()
