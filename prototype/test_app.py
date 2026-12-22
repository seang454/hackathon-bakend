"""Local tests using real boundaries and trained pipeline, no outbound calls."""
import unittest
from datetime import timedelta
from .environment import today, FIELDS, summarize
from unittest.mock import AsyncMock,patch
from fastapi.testclient import TestClient
from .app import app, estimator, catalog
from .features import frame

class PrototypeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.client=TestClient(app)
        cls.site=next(i for i in cls.client.get('/api/locations').json() if i['id']=='KHM.002.003.008')
        cls.query=dict(lat=cls.site['lat'],lon=cls.site['lon'],planted=today().isoformat(),cutoff=(today()+timedelta(days=15)).isoformat())
        cls.farm=dict(**cls.query,commune=cls.site['id'],area=2,confirmed=True,crop='101')

    def test_all_points(self):
        for p in catalog().items:
            self.assertEqual(catalog().resolve(p['lat'],p['lon'])['id'],p['id'])

    def test_outages_and_prediction(self):
        with patch('prototype.environment.retrieve',new=AsyncMock(side_effect=OSError())):
            env=self.client.get('/api/environment',params=self.query).json()
        self.assertIsNone(env['rain'])
        self.assertIsNone(env['weather'])
        self.assertEqual(env['month'],(today().month-2)%12+1)
        self.assertEqual(env['basis'],'historical_monthly_mean')
        x=frame([dict(PROVINCE_ID=self.site['code'],S4_Q11=today().month,AREA_PLANTEDHA=2,**env['inputs'])])
        result=self.client.post('/api/predict',json=self.farm).json()
        self.assertAlmostEqual(result['kg_ha'],float(estimator().predict(x)[0]))
        self.assertAlmostEqual(result['production_tonnes'],result['kg_ha']*2/1000)
        self.assertGreater(result['kg_ha'],0)
        alt=self.client.post('/api/predict',json={**self.farm,'cutoff':'9999-12-31','irrigation':'no'}).json()
        self.assertEqual(result['kg_ha'],alt['kg_ha'])

    def test_future_dates(self):
        for date_string in [today().isoformat(),'2096-02-29','9999-12-31']:
            req={**self.farm,'planted':date_string,'cutoff':date_string}
            r=self.client.post('/api/predict',json=req)
            self.assertEqual(r.status_code,200,r.text)
        with patch('prototype.environment.retrieve',new=AsyncMock(side_effect=OSError())):
            r=self.client.get('/api/environment',params={**self.query,'planted':'2099-01-01','cutoff':'2103-06-12'})
            self.assertEqual(r.json()['forecast_status'],'beyond')
            self.assertEqual(r.json()['month'],12)
            self.assertIsNone(r.json()['rain'])

    def test_forecast_window(self):
        day=today()
        series={field:[1,2,3,4] for field in FIELDS}
        series['time']=[(day+timedelta(days=i)).isoformat() for i in range(4)]
        series['precipitation_sum']=[100,0,20,100]
        data={'daily':series}
        result=summarize(data,day,day+timedelta(days=1),day+timedelta(days=2))
        self.assertEqual(result['rain'],dict(total=20,daily=10,dry=1,heavy=1,days=2))
        self.assertEqual(result['weather']['mean'],2.5)
        series['temperature_2m_mean'][2]=None
        self.assertEqual(summarize(data,day,day,day+timedelta(days=60))['forecast_end'],day+timedelta(days=1))

    def test_validation(self):
        for change in [dict(area=0),dict(crop='102'),dict(confirmed=False),dict(lat=0),
                       dict(planted=(today()-timedelta(days=1)).isoformat()),dict(cutoff=(today()-timedelta(days=1)).isoformat()),dict(rain_mm=123)]:
            self.assertEqual(self.client.post('/api/predict',json={**self.farm,**change}).status_code,422)
        self.assertEqual(self.client.post('/api/predict',json={**self.farm,'commune':'wrong'}).status_code,409)

if __name__=='__main__':
    unittest.main()
