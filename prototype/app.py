from datetime import date, datetime
from zoneinfo import ZoneInfo
from typing import Literal
from functools import lru_cache
from math import isfinite

import joblib
from dotenv import load_dotenv
from fastapi import FastAPI, HTTPException, Query
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, ConfigDict, Field

from .features import ROOT, INPUTS, frame
from .environment import provincial, conditions, today
from .locations import Locations

load_dotenv(ROOT/'prototype/.env')
app=FastAPI(title='Srov • CAS crop 101')
try:
    locations=Locations()
except FileNotFoundError:
    locations=None

def catalog():
    if locations is None:
        raise HTTPException(503,'Location files missing. Follow prototype/README.md.')
    return locations

def resolve(lat,lon):
    try:
        return catalog().resolve(lat,lon)
    except ValueError as exc:
        raise HTTPException(422,str(exc)) from exc

@app.get('/api/locations')
def places(lat:float|None=None,lon:float|None=None,boundary:str|None=None):
    geo=catalog()
    if boundary is not None:
        if boundary not in geo.by_id:
            raise HTTPException(404,'Unknown commune.')
        return geo.boundary(boundary)
    if lat is None and lon is None:
        return geo.items
    if lat is None or lon is None or not (-90<=lat<=90 and -180<=lon<=180):
        raise HTTPException(422,'Enter a valid location.')
    return resolve(lat,lon)

def context(lat,lon,planted,cutoff):
    if planted<today():
        raise HTTPException(422,'Choose today or a future planting date.')
    if cutoff<planted:
        raise HTTPException(422,'The end date must be on or after planting.')
    place=resolve(lat,lon)
    try:
        baseline=provincial(place['code'],planted)
    except (KeyError,ValueError,OSError) as exc:
        raise HTTPException(503,'Required provincial monthly or soil data unavailable. Check the local cache.') from exc
    return dict(location=place,**baseline)

@app.get('/api/environment')
async def environment(planted:date,cutoff:date,lat:float=Query(ge=10,le=15),lon:float=Query(ge=102,le=108)):
    c=context(lat,lon,planted,cutoff)
    return {**c,**await conditions(lat,lon,planted,cutoff)}

class Farm(BaseModel):
    model_config=ConfigDict(extra='forbid',allow_inf_nan=False)
    lat:float=Field(ge=10,le=15)
    lon:float=Field(ge=102,le=108)
    commune:str=Field(max_length=60)
    confirmed:Literal[True]
    crop:Literal['101']
    planted:date
    cutoff:date
    area:float=Field(ge=.0045,le=44)
    irrigation:Literal['unknown','yes','no']='unknown'

@lru_cache
def estimator():
    try:
        m=joblib.load(ROOT/'models/crop101_four_source.joblib')
        if list(m.feature_names_in_)!=INPUTS:
            raise ValueError('feature mismatch')
        return m
    except (OSError,ValueError,AttributeError,ImportError) as exc:
        raise HTTPException(503,'Model 4 missing or incompatible. Run the prototype training step.') from exc

@app.post('/api/predict')
def predict(f:Farm):
    ctx=context(f.lat,f.lon,f.planted,f.cutoff)
    place=ctx['location']
    if place['id']!=f.commune:
        raise HTTPException(409,'Location changed. Confirm the mapped commune again.')
    x=frame([dict(PROVINCE_ID=place['code'],S4_Q11=f.planted.month,AREA_PLANTEDHA=f.area,**ctx['inputs'])])
    kg=float(estimator().predict(x)[0])
    if not isfinite(kg) or kg<0:
        raise HTTPException(503,'The model did not return a usable estimate.')
    return {**ctx,'crop':f.crop,'area':f.area,'planted':f.planted,'cutoff':f.cutoff,
        'kg_ha':kg,'tonnes_ha':kg/1000,'production_tonnes':kg*f.area/1000,
        'predicted_at':datetime.now(ZoneInfo('Asia/Phnom_Penh')).isoformat()}

app.mount('/',StaticFiles(directory=ROOT/'prototype/static',html=True))
