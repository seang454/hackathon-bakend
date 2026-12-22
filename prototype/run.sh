#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
export DYLD_LIBRARY_PATH="$PWD/.venv-compare/lib${DYLD_LIBRARY_PATH:+:$DYLD_LIBRARY_PATH}"
export OMP_NUM_THREADS=2
exec .venv-compare/bin/python -m uvicorn prototype.app:app --host 127.0.0.1 --port "${PORT:-8010}" --no-access-log
