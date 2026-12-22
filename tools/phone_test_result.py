"""Shows the emulator test results on the GitHub run page. Fails if no test ran."""
import glob
import sys
import xml.etree.ElementTree as ET

cases = [c for f in glob.glob("app/build/outputs/androidTest-results/connected/**/TEST-*.xml", recursive=True)
         for c in ET.parse(f).iter("testcase")]
bad = 0
for case in cases:
    problem = next((c for c in case if c.tag in ("failure", "error", "skipped")), None)
    bad += problem is not None
    text = "" if problem is None else ": " + (problem.text or problem.tag)[:1500]
    text = text.replace("%", "%25").replace("\r", "").replace("\n", "%0A")
    print(f"::{'error' if text else 'notice'}::{case.get('name')} {'did not pass' if text else 'passed'} "
          f"in {case.get('time')} s{text}")
if not cases:
    print("::error::No phone test ran")
sys.exit(1 if bad or not cases else 0)
