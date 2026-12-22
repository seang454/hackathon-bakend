# %% 1. Each observation is a harvest. Confirm crop codes before changing scope.
import pandas as pd
d=pd.read_stata('data/raw/S4_HARVESTED.dta',convert_categoricals=False)

import numpy as np
from sklearn.model_selection import GroupShuffleSplit, GroupKFold, cross_val_score
from sklearn.pipeline import make_pipeline
from sklearn.compose import ColumnTransformer
from sklearn.preprocessing import OneHotEncoder
from sklearn.dummy import DummyRegressor
from sklearn.ensemble import RandomForestRegressor
from sklearn.metrics import mean_absolute_error, root_mean_squared_error, r2_score
import joblib

a=d.loc[d.S4_CROP__id=='101'].copy()
key=['holding_id','S4_CROP__id','S4_PARCELHOMELOT__id','S4_HARVESTED__id']
assert len(a) and not a.duplicated(key).any()
print('Missing values',a.isna().sum())
valid=(a.PRODUCTION>=0)&(a.AREA_HARVESTEDHA>0)&(a.AREA_PLANTEDHA>0)&a.S4_Q11.between(1,12)&a.holding_id.ne('')
print('Excluded',len(a)-valid.sum())
a=a.loc[valid].reset_index(drop=True)
y=a.PRODUCTION/a.AREA_HARVESTEDHA
print(y.describe())

# %% 2. Use planting-time inputs only. Month is seasonal, province is categorical.
X=a[['PROVINCE_ID','S4_Q11','AREA_PLANTEDHA']].copy()
groups=a.holding_id
train,test=next(GroupShuffleSplit(n_splits=1,test_size=.2,random_state=42).split(X,y,groups))
assert set(groups[train]).isdisjoint(groups[test])
print('Rows and holdings per split',[(len(i),groups[i].nunique()) for i in (train,test)])

# %% 3. Compare models by average absolute error on unseen training holdings.
encode=ColumnTransformer([('categories',OneHotEncoder(handle_unknown='ignore'),
                           ['PROVINCE_ID','S4_Q11'])],remainder='passthrough')
models={'median':DummyRegressor(strategy='median'),
        'forest':make_pipeline(encode,RandomForestRegressor(n_estimators=100,
                    min_samples_leaf=25,random_state=42,n_jobs=2))}
scores={}
for name,model in models.items():
    errors=-cross_val_score(model,X.iloc[train],y[train],groups=groups[train],
                            cv=GroupKFold(5),scoring='neg_mean_absolute_error')
    scores[name]=errors.mean()
    print(name,errors.round(1),scores[name])
    model.fit(X.iloc[train],y[train])
best=min(scores,key=scores.get)
joblib.dump(models[best],'models/crop101.joblib')

# %% 4. Evaluate the selected model and reference on the untouched test holdings.
for name in dict.fromkeys(['median',best]):
    pred=models[name].predict(X.iloc[test])
    truth=y[test]
    print(name,'MAE RMSE R2',mean_absolute_error(truth,pred),
          root_mean_squared_error(truth,pred),r2_score(truth,pred))
# Resample whole holdings to retain dependence between harvests.
audit=X.iloc[test].assign(error=pred-truth,absolute=abs(pred-truth),holding=groups[test])
totals=audit.groupby('holding').absolute.agg(['sum','size']).to_numpy()
rng=np.random.default_rng(42)
draws=np.array([totals[rng.integers(len(totals),size=len(totals))].sum(axis=0)
                for _ in range(1000)])
print('Approximate 95% MAE interval',np.percentile(draws[:,0]/draws[:,1],[2.5,97.5]))
province=audit.groupby('PROVINCE_ID').agg(holdings=('holding','nunique'),
                      MAE=('absolute','mean'),bias=('error','mean'))
province.to_csv('reports/province_errors.csv')
print(province.query('holdings >= 30').sort_values('MAE').iloc[[0,-1]])
