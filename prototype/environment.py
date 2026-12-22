"""Provincial seasonal baselines for planning, plus short-range field forecasts."""
import asyncio
import os
from datetime import date, datetime, timedelta
from functools import lru_cache
from math import isfinite
from time import monotonic
from zoneinfo import ZoneInfo

import httpx

from .features import CLIMATE, SOIL, tables

ZONE = ZoneInfo('Asia/Phnom_Penh')
FIELDS = ['temperature_2m_mean','temperature_2m_max','temperature_2m_min','relative_humidity_2m_mean',
          'shortwave_radiation_sum','et0_fao_evapotranspiration','precipitation_sum']
FORECAST_DAYS = 16
CACHE = {}

def today():
    return datetime.now(ZONE).date()

@lru_cache
def inputs():
    return tables()

def provincial(code, planted):
    """Use only previous-month analogues from completed historical years."""
    soil, climate = inputs()
    key = f'ASIKHM{int(code):03}'
    month = (planted.replace(day=1)-timedelta(days=1)).month
    history = climate.loc[key, CLIMATE]
    history = history[history.index.str.endswith(f'-{month:02d}') & (history.index < today().strftime('%Y-%m'))]
    if history.empty or history.isna().any().any():
        raise ValueError('Incomplete seasonal history')
    values = {**history.mean().to_dict(), **soil.loc[key,SOIL].to_dict()}
    if not all(map(isfinite,values.values())):
        raise ValueError('Incomplete environmental record')
    years = sorted(int(m[:4]) for m in history.index)
    return dict(month=month, years=years, inputs=values, basis='historical_monthly_mean')

async def retrieve(lat,lon,day):
    key=(round(lat,4),round(lon,4),day)
    if key in CACHE and monotonic()-CACHE[key][0]<900:
        return CACHE[key][1]
    timeout=min(45,max(1,float(os.getenv('REQUEST_TIMEOUT','12'))))
    async with httpx.AsyncClient(follow_redirects=True,timeout=timeout) as client:
        response=await asyncio.wait_for(client.get('https://api.open-meteo.com/v1/forecast',params={
            'latitude':key[0], 'longitude':key[1], 'timezone':str(ZONE),
            'current':'temperature_2m','daily':','.join(FIELDS),'forecast_days':FORECAST_DAYS
        }),timeout)
        response.raise_for_status()
        data=response.json()
    if len(CACHE)>=100:
        CACHE.clear()
    CACHE[key]=(monotonic(),data)
    return data

def summarize(data,day,start,end):
    daily=data['daily']
    rows=[]
    for i,stamp in enumerate(daily['time']):
        dt=date.fromisoformat(stamp)
        if dt<start:
            continue
        if dt>end or dt>=day+timedelta(days=FORECAST_DAYS):
            break
        row=[daily[name][i] for name in FIELDS]
        if (dt-start).days!=len(rows) or not all(isinstance(v,(int,float)) and isfinite(v) for v in row) or row[-1]<0:
            break
        rows.append(row)
    if not rows:
        return {}
    t,hi,lo,rh,sun,et,rain=zip(*rows)
    count=len(rows)
    return dict(forecast_start=start,forecast_end=start+timedelta(days=count-1),
                weather=dict(mean=sum(t)/count,high=max(hi),low=min(lo),humidity=sum(rh)/count,
                             radiation=sum(sun)/count,et=sum(et),days=count),
                rain=dict(total=sum(rain),daily=sum(rain)/count,dry=sum(x<1 for x in rain),
                          heavy=sum(x>=20 for x in rain),days=count))

async def conditions(lat,lon,start,end):
    day=today()
    result=dict(current=None,weather=None,rain=None,forecast_start=None,forecast_end=None,
                forecast_status='unavailable',forecast_days=FORECAST_DAYS)
    try:
        data=await retrieve(lat,lon,day)
        current=data.get('current') or {}
        temp=current.get('temperature_2m')
        if isinstance(temp,(int,float)) and isfinite(temp) and current.get('time','').startswith(day.isoformat()):
            result['current']=current
        result.update(summarize(data,day,start,end))
        if result['forecast_end']:
            result['forecast_status']='complete' if result['forecast_end']==end else 'partial'
    except (httpx.HTTPError,ValueError,KeyError,TypeError,IndexError,OSError,asyncio.TimeoutError):
        pass
    if start>=day+timedelta(days=FORECAST_DAYS):
        result['forecast_status']='beyond'
    return result
