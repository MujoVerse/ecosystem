#!/usr/bin/env python3
"""Compare A3 numeric payloads, ignoring UUIDs and wall-clock metadata.

Clock fields are compared relative to their first sample, so two runs of the
same script that start recording at different world times still match, while
a changed step rate or a skipped step does not.
"""
import argparse
import json
from pathlib import Path
import numpy as np

RELATIVE_CLOCK_FIELDS = ("time", "native_step")
CLOCK_TOLERANCE_SECONDS = 1e-9


def _payload(archive, key):
    value = archive[key]
    if key in RELATIVE_CLOCK_FIELDS and value.size:
        return value - value.reshape(-1)[0]
    return value


p = argparse.ArgumentParser(description=__doc__)
p.add_argument("before", type=Path)
p.add_argument("after", type=Path)
p.add_argument("--output", type=Path)
p.add_argument("--metadata", action="store_true",
               help="Also compare metadata JSON, ignoring only UUID and real-time start/stop")
a = p.parse_args()
report = {"before": str(a.before), "after": str(a.after), "fields": {}}
passed = True
with np.load(a.before, allow_pickle=False) as before, np.load(a.after, allow_pickle=False) as after:
    if set(before.files) != set(after.files):
        passed = False
        report["field_sets_identical"] = False
    for key in sorted(set(before.files) & set(after.files)):
        x, y = _payload(before, key), _payload(after, key)
        same = x.shape == y.shape
        difference = float(np.max(np.abs(x - y), initial=0)) if same and np.issubdtype(x.dtype, np.number) else None
        identical = same and x.dtype == y.dtype and bool(np.array_equal(x, y))
        if not identical and key in RELATIVE_CLOCK_FIELDS and same and x.dtype == y.dtype \
                and np.issubdtype(x.dtype, np.floating):
            # Rebasing two float clocks leaves rounding error; a real timing change is >= one step.
            identical = bool(np.allclose(x, y, rtol=0, atol=CLOCK_TOLERANCE_SECONDS))
        report["fields"][key] = {"before_shape": list(x.shape), "after_shape": list(y.shape),
                                 "before_dtype": str(x.dtype), "after_dtype": str(y.dtype),
                                 "maximum_difference": difference, "identical": identical}
        passed &= identical
if a.metadata:
    ignored = {"entity_uuid", "start_real_time", "stop_real_time"}
    documents = []
    for path in (a.before, a.after):
        document = json.loads(path.with_suffix(".meta.json").read_text())
        documents.append({k: v for k, v in document.items() if k not in ignored})
    canonical = lambda value: json.dumps(value, sort_keys=True, separators=(",", ":"))
    changed = sorted(k for k in documents[0].keys() | documents[1].keys()
                     if k not in documents[0] or k not in documents[1]
                     or canonical(documents[0][k]) != canonical(documents[1][k]))
    report["metadata"] = {"identical": not changed, "changed_keys": changed,
                          "ignored_identity_fields": sorted(ignored),
                          "comparison": "Canonical JSON; numeric tokens retain int/float distinction"}
    passed &= not changed
report["passed"] = passed
text = json.dumps(report, indent=2) + "\n"
if a.output:
    a.output.parent.mkdir(parents=True, exist_ok=True)
    a.output.write_text(text)
print(text, end="")
raise SystemExit(0 if passed else 1)
