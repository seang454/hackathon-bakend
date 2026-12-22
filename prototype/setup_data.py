"""Copy public and preprocessed input tables into the local ignored data directory."""
import argparse
import shutil
from pathlib import Path
from .features import ROOT, DATA

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--lists',type=Path,default=Path.home()/'Downloads')
    ap.add_argument('--boundaries',type=Path,default=Path('/private/tmp/khm.zip'))
    ap.add_argument('--enriched',type=Path,default=ROOT.parent/'crop_yield_pred/data/enriched')
    args=ap.parse_args()
    DATA.mkdir(parents=True,exist_ok=True)
    files={'boundaries.zip':args.boundaries}
    for name in ['CambodiaCommuneList2025.csv','CambodiaProvinceList2025.csv']:
        files[name]=args.lists/name
    for name in ['soil.csv','monthly.csv']:
        files[name]=args.enriched/name
    for name,path in files.items():
        target=DATA/name
        if not target.exists():
            if not path.is_file():
                ap.error(f'Missing {path}. See prototype/README.md for source paths.')
            shutil.copyfile(path,target)
    from .locations import Locations
    places=Locations()
    print(len(places.items),'communes with boundaries,',sum(p['local_match'] for p in places.items),'matched local codes and names')

if __name__=='__main__':
    main()
