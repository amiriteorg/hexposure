#!/usr/bin/env python3
"""Prints the results of the last test run, with what the tests wrote."""
import glob, pathlib, sys
import xml.etree.ElementTree as xml

root = pathlib.Path(__file__).parent.parent
for path in sorted(glob.glob(str(root / "*/build/test-results/*/*.xml"))):
    suite = xml.parse(path).getroot()
    print(suite.get("name"), *(f"{k}={suite.get(k)}" for k in ("tests", "skipped", "failures", "errors")))
    for case in suite.iter("testcase"):
        for bad in list(case.iter("failure")) + list(case.iter("error")):
            print("  FAILED", case.get("name"), "\n   ", "\n    ".join((bad.text or "").splitlines()[:6]))
    out = (suite.findtext("system-out") or "").strip()
    if out and "-v" in sys.argv:
        print("   ", out.replace("\n", "\n    "))
