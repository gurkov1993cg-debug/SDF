#!/usr/bin/env python3
import hashlib, json, sys
from pathlib import Path
root=Path(sys.argv[1]).resolve()
records=json.loads(Path(sys.argv[2]).read_text())['files']
for record in records:
    path=(root/record['path']).resolve()
    if not path.is_relative_to(root): raise SystemExit('Unsafe manifest path')
    if not path.is_file(): raise SystemExit('Missing source: '+record['path'])
    content=path.read_bytes()
    if len(content)!=record['bytes'] or hashlib.sha256(content).hexdigest()!=record['sha256']:
        raise SystemExit('Source mismatch: '+record['path'])
print('Verified exact source files:',len(records))
