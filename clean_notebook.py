"""Git clean filter. Keep cell sources and remove local outputs and metadata."""
import json
import sys

source = sys.stdin.read()
if source.strip():
    notebook = json.loads(source)
    notebook["metadata"] = {}
    for cell in notebook["cells"]:
        cell["metadata"] = {}
        cell.pop("attachments", None)
        if cell["cell_type"] == "code":
            cell["outputs"] = []
            cell["execution_count"] = None
    json.dump(notebook, sys.stdout, ensure_ascii=False, indent=1)
    print()
