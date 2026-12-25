"""Names the failed tests and why, for a machine whose logs nobody can open. usage: failed_tests.py <folder with JUnit's XML>"""
import glob, sys
import xml.etree.ElementTree as E

for path in sorted(glob.glob(f"{sys.argv[1]}/*.xml")):
    for case in E.parse(path).getroot().iter("testcase"):
        for bad in case.findall("failure") + case.findall("error"):
            lines = [l.strip() for l in (bad.text or "").splitlines() if l.strip()]
            here = [l for l in lines if "sshpal" in l and l.startswith("at ")][:3]
            print(f"{case.get('classname').split('.')[-1]}.{case.get('name')}: " + " | ".join([l for l in lines if not l.startswith("at ")][:4] + here))
