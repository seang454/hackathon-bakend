"""One typed feature builder shared by the demo fitting and serving paths."""
from datetime import timedelta
import pandas as pd
from yield_features import ROOT, SETS, planting_features

DATA = ROOT/'data/prototype'
SOIL = ['ph','clay_pct','sand_pct','silt_pct','carbon_g_kg','nitrogen_g_kg']
CLIMATE = ['temp_c','high_c','low_c','rain_mm']
INPUTS = SETS['planting_only'] + CLIMATE + SOIL

def tables():
    soil = pd.read_csv(DATA/'soil.csv').set_index('province_code',verify_integrity=True)
    climate = pd.read_csv(DATA/'monthly.csv').set_index(['province_code','month'],verify_integrity=True)
    return soil, climate

def profile(soil, climate, province, planted):
    code = f'ASIKHM{int(province):03}'
    period = (planted.replace(day=1)-timedelta(days=1)).strftime('%Y-%m')
    values = {**climate.loc[(code,period),CLIMATE].to_dict(),**soil.loc[code,SOIL].to_dict()}
    if not all(pd.notna(v) for v in values.values()):
        raise ValueError('Incomplete environmental record')
    return period, values

def frame(rows):
    df = pd.DataFrame(rows)
    df['PROVINCE_ID'] = df.PROVINCE_ID.astype(int).astype(str)
    df['S4_Q11'] = df.S4_Q11.astype(float)
    df['AREA_PLANTEDHA'] = df.AREA_PLANTEDHA.astype(float)
    x = planting_features(df)
    x[CLIMATE+SOIL] = df[CLIMATE+SOIL].astype(float)
    return x[INPUTS]

# Observed planted hectares in CAS 2024.
AREA_LIMITS = {'101': (.0045, 44), '102': (.02, 14), '203': (.0005, 16), '105': (.001, 16)}
