#!/usr/bin/env python3
"""Checks the translations against the English default (res/values/strings.xml):
same string and plural names, same placeholders (%1$s, %2$d, %d …), help text present.
Usage: python3 test/check_strings.py [path/to/res]"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

RES = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res")
PH = re.compile(r"%(?:\d+\$)?[sdf]")


def load(path):
    root = ET.parse(path).getroot()
    strings, plurals = {}, {}
    for e in root:
        name = e.get("name")
        if e.tag == "string":
            if e.get("translatable") == "false":
                continue
            strings[name] = "".join(e.itertext())
        elif e.tag == "plurals":
            plurals[name] = {i.get("quantity"): "".join(i.itertext()) for i in e}
    return strings, plurals


def placeholders(text):
    return sorted(PH.findall(text))


base_s, base_p = load(os.path.join(RES, "values", "strings.xml"))
problems = 0
files = sorted(glob.glob(os.path.join(RES, "values-*", "strings.xml")))
for path in files:
    lang = os.path.basename(os.path.dirname(path))[len("values-"):]
    s, p = load(path)
    for name in base_s:
        if name not in s:
            print(f"{lang}: missing string {name}")
            problems += 1
        elif placeholders(s[name]) != placeholders(base_s[name]):
            print(f"{lang}: placeholders differ in {name}: {placeholders(s[name])} vs {placeholders(base_s[name])}")
            problems += 1
    for name in s:
        if name not in base_s:
            print(f"{lang}: unknown string {name}")
            problems += 1
    for name, items in base_p.items():
        if name not in p:
            print(f"{lang}: missing plurals {name}")
            problems += 1
            continue
        if "other" not in p[name]:
            print(f"{lang}: plurals {name} has no 'other'")
            problems += 1
        want = placeholders(items["other"])
        for q, text in p[name].items():
            if placeholders(text) != want:
                print(f"{lang}: placeholders differ in {name}[{q}]")
                problems += 1
print(f"{len(files)} translations, {len(base_s)} strings, {len(base_p)} plurals: "
      + ("OK" if problems == 0 else f"{problems} problem(s)"))
sys.exit(1 if problems else 0)
