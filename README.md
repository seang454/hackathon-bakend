# Crop yield estimation with Cambodia CAS 2024

Research workflow for crop code 101. The project combines survey sections, estimates production per harvested hectare, compares regression models and checks transfer to new farms, provinces and planting periods.

## Data and privacy

Obtain authorized access through the [NIS CAS 2024 catalog](https://microdata.nis.gov.kh/index.php/catalog/47). Place the eight original Stata files in `data/raw/`. The data, generated reports, trained models and environments stay local. Before staging notebooks in a fresh clone, configure the output filter and inspect the staged changes.

```sh
git config filter.cas-clean.clean 'python3 clean_notebook.py'
git config filter.cas-clean.required true
```

## Reproduce locally

The original environment used macOS, Python 3.15 for analysis and Python 3.10 for the comparison environment. XGBoost needs an OpenMP runtime on macOS. Install it with `brew install libomp` if missing. Run from the repository root.

```sh
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
python3.10 -m venv .venv-compare
.venv-compare/bin/pip install -r requirements-compare.txt
source .venv/bin/activate
mkdir -p data/processed data/external models reports
python yield_model.py
python combine_yield.py
python compare_yield.py
python optimize_yield.py
python explain_yield.py
python geographic_validation.py
python refresh_weather.py
python final_evaluation.py
python predict_yield.py
```

The weather step downloads public province boundaries and prior-month ERA5 weather. It requires internet access and curl. See notebook 09 for sources and limitations. Run notebooks 02 through 11 in order using the analysis environment to generate the additional figures and diagnostics.

## Prediction scope

Use `python predict_yield.py --province 2 --month 6 --area 2` for a three-input example after fitting. Notebook 11 shows the expanded survey inputs. The interval model uses its own calibration. Predictions apply to harvested crop 101, with limited evidence for future seasons. See notebook 10 for model evaluation and notebook 08 for survey-weighted historical estimation.
