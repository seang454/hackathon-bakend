"""Run from project root. Retrospective CAS 2024 analysis for crop 101."""
import pandas as pd
import pyreadstat
import joblib
from sklearn.model_selection import GroupShuffleSplit, GroupKFold, cross_val_score
from sklearn.compose import ColumnTransformer
from sklearn.preprocessing import OneHotEncoder
from sklearn.impute import SimpleImputer
from sklearn.pipeline import make_pipeline
from sklearn.ensemble import RandomForestRegressor
from sklearn.metrics import mean_absolute_error, root_mean_squared_error, r2_score

H,C,L,R='holding_id','S4_CROP__id','S4_PARCELHOMELOT__id','S4_HARVESTED__id'
key=[H,C,L,R]
def read(name):
    return pyreadstat.read_dta('data/raw/'+name+'.dta')[0]

def crop(name):
    table=read(name).rename(columns={'S5_CROPSEED__id':C})
    return table.loc[table[C]=='101'].copy()

base=['PROVINCE_ID','S4_Q11','AREA_PLANTEDHA']
seeds=['S5_Q01','S5_Q02__1','S5_Q02__2','S5_Q02__3']
features=base+seeds+['parcel_count','holding_area_ha','land_use_types']

def build():
    a=crop('S4_HARVESTED')
    assert not a.duplicated(key).any()
    valid=(a.PRODUCTION>=0)&(a.AREA_HARVESTEDHA>0)&(a.AREA_PLANTEDHA>0)&a.S4_Q11.between(1,12)
    print('Excluded',sum(~valid))
    a=a.loc[valid,key+base+['S4_Q12','weight','PRODUCTION','AREA_HARVESTEDHA']].reset_index(drop=True)
    a['yield_kg_ha']=a.PRODUCTION/a.AREA_HARVESTEDHA
    original=a[key].copy()
    def join(name,right,keys):
        nonlocal a
        assert right[keys].notna().all().all()
        a=a.merge(right,on=keys,how='left',validate='many_to_one',indicator=True)
        print(name,'unmatched harvests',a.pop('_merge').eq('left_only').sum())
        pd.testing.assert_frame_equal(a[key],original)
    join('holding',read('CAS2024_FINAL')[[H,'Holding_TYPE','PROVINCE_ID']],[H,'PROVINCE_ID'])
    join('crop',crop('S4_CROP')[[H,C,L,'S4_Q09','S4_Q19']],[H,C,L])
    join('seed',crop('S5_CROPSEED')[[H,C]+seeds],[H,C])
    # The S4 parcel/home lot category is not the S3 parcel number.
    parcels=read('S3_PARCEL')
    assert not parcels.duplicated([H,'S3_PARCEL__id']).any()
    join('parcel',parcels.groupby(H).agg(parcel_count=('S3_PARCEL__id','size'),
         holding_area_ha=('PARCELHA',lambda x:x.sum(min_count=1))).reset_index(),[H])
    for name,col,out in [('S3_LANDUSE_PARCEL','S3_LANDUSE_PARCEL__id','land_use_types'),
                         ('S5_INPUTS','S5_INPUTS__id','input_types'),
                         ('S13_SHOCKS','S13_SHOCKS__id','shock_types')]:
        join(name,read(name).groupby(H)[col].nunique().rename(out).reset_index(),[H])
    a.to_csv('data/processed/crop101.csv',index=False)
    print(len(a),'harvests',a[H].nunique(),'holdings')
    return a

def train(a):
    y=a.yield_kg_ha
    groups=a[H]
    tr,te=next(GroupShuffleSplit(n_splits=1,test_size=.2,random_state=42).split(a,y,groups))
    assert set(groups[tr]).isdisjoint(groups[te])
    # Keep survey-period input and shock reports, irrigation and outcomes out of X.
    X=a[features]
    prep=ColumnTransformer([('category',OneHotEncoder(handle_unknown='ignore'),base[:2]),
                            ('numeric',SimpleImputer(strategy='median',add_indicator=True),features[2:])])
    model=make_pipeline(prep,RandomForestRegressor(n_estimators=100,min_samples_leaf=25,
                                                  random_state=42,n_jobs=2))
    scores=-cross_val_score(model,X.iloc[tr],y.iloc[tr],groups=groups.iloc[tr],
                            cv=GroupKFold(5),scoring='neg_mean_absolute_error')
    print('Fold MAEs',scores,'mean',scores.mean())
    model.fit(X.iloc[tr],y.iloc[tr])
    pred=model.predict(X.iloc[te])
    truth=y.iloc[te]
    print('MAE RMSE R2',mean_absolute_error(truth,pred),root_mean_squared_error(truth,pred),r2_score(truth,pred))
    a.iloc[te][key+['yield_kg_ha']].assign(predicted_kg_ha=pred).to_csv('reports/combined_predictions.csv',index=False)
    joblib.dump(model,'models/combined101.joblib')

if __name__=='__main__':
    train(build())
