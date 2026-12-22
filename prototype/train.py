"""Fit only the new four-source specification. Existing artifacts are untouched."""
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

def main():
    d = pd.read_csv(ROOT/'data/processed/crop101.csv')
    dev = pd.read_csv(ROOT/'data/processed/crop101_train_features.csv',usecols=KEY)
    d = d.merge(dev.assign(development=True),on=KEY,how='left',validate='one_to_one')
    tr = d.development.notna()
    assert tr.sum()==9161 and (~tr).sum()==2289 and set(d[tr][H]).isdisjoint(d[~tr][H])
    soil,climate = tables()
    values = {}
    for p,y,m in d[['PROVINCE_ID','S4_Q12','S4_Q11']].drop_duplicates().values:
        values[p,y,m]=profile(soil,climate,p,date(int(y),int(m),1))[1]
    x = frame([{**row,**values[row['PROVINCE_ID'],row['S4_Q12'],row['S4_Q11']]}
               for row in d[['PROVINCE_ID','S4_Q12','S4_Q11','AREA_PLANTEDHA']].to_dict('records')])
    enc=ColumnTransformer([('cat',OneHotEncoder(handle_unknown='ignore'),[c for c in INPUTS if c in CATEGORIES])],
                          remainder='passthrough',sparse_threshold=1.0)
    model=make_pipeline(enc,XGBRegressor(random_state=42,n_jobs=2,**GRID['XGBoost']['robust']))
    model.fit(x[tr],d.loc[tr,Y])
    pred=model.predict(x[~tr])
    scores={'mae':float(mean_absolute_error(d.loc[~tr,Y],pred)),'rows':int(tr.sum()),
            'evaluation_rows':len(pred),'features':INPUTS}
    joblib.dump(model,ROOT/'models/crop101_four_source.joblib')
    (DATA/'evaluation.json').write_text(json.dumps(scores,indent=2))
    print(scores)

if __name__=='__main__':
    main()
