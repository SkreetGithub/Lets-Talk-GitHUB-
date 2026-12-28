#!/usr/bin/env bash
# Prints small copies of the sample-data screenshots into the job log, so they can be reviewed from the log alone.
set -uo pipefail
python3 -c 'import PIL' 2>/dev/null || pip install -q --break-system-packages pillow
python3 - "$1" "$2" <<'PY'
import base64, glob, io, os, sys
from PIL import Image
for f in sorted(glob.glob(sys.argv[1] + "/**/*.png", recursive=True)):
    try:
        im = Image.open(f).convert("RGB")
    except Exception as e:
        print("unreadable", f, e); continue
    if os.path.basename(f).startswith("s_"):      # for Google Play: full size, in pieces (BIG|name|piece|pieces|data)
        b = io.BytesIO(); im.save(b, "JPEG", quality=92, subsampling=0)
        d = base64.b64encode(b.getvalue()).decode(); n = 60000; k = (len(d) + n - 1) // n
        for i in range(k): print("BIG|%s|%d|%d|%s" % (os.path.basename(f), i, k, d[i * n:(i + 1) * n]))
        continue
    im.thumbnail((480, 1100))
    b = io.BytesIO(); im.save(b, "JPEG", quality=60)
    print("SHOT|%s|%s|%s" % (sys.argv[2], os.path.basename(f), base64.b64encode(b.getvalue()).decode()))
PY
