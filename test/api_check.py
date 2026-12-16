#!/usr/bin/env python3
"""Lists framework methods/fields referenced by the app's .class files that do not exist in a given android.jar
(e.g. API 29 = minSdk). Every hit must be guarded by an SDK_INT check in the source."""
import struct, sys, zipfile, os

def parse_class(data):
    cp_count = struct.unpack(">H", data[8:10])[0]
    cp = [None] * cp_count
    i = 10; k = 1
    while k < cp_count:
        tag = data[i]
        if tag == 1:
            l = struct.unpack(">H", data[i+1:i+3])[0]; cp[k] = ("utf8", data[i+3:i+3+l].decode("utf-8", "replace")); i += 3 + l
        elif tag in (3, 4): cp[k] = ("num",); i += 5
        elif tag in (5, 6): cp[k] = ("num",); i += 9; k += 1
        elif tag == 7: cp[k] = ("class", struct.unpack(">H", data[i+1:i+3])[0]); i += 3
        elif tag == 8: cp[k] = ("string",); i += 3
        elif tag in (9, 10, 11): cp[k] = ({9:"field",10:"method",11:"imethod"}[tag],) + struct.unpack(">HH", data[i+1:i+5]); i += 5
        elif tag == 12: cp[k] = ("nat",) + struct.unpack(">HH", data[i+1:i+5]); i += 5
        elif tag == 15: cp[k] = ("mh",); i += 4
        elif tag == 16: cp[k] = ("mt",); i += 3
        elif tag in (17, 18): cp[k] = ("dyn",); i += 5
        elif tag in (19, 20): cp[k] = ("mod",); i += 3
        else: raise Exception("tag %d" % tag)
        k += 1
    def utf(ix): return cp[ix][1]
    def cname(ix): return utf(cp[ix][1])
    access, this_ix, super_ix = struct.unpack(">HHH", data[i:i+6]); i += 6
    n_if = struct.unpack(">H", data[i:i+2])[0]; i += 2
    ifaces = [cname(struct.unpack(">H", data[i+2*j:i+2*j+2])[0]) for j in range(n_if)]; i += 2 * n_if
    members = {"field": set(), "method": set()}
    for kind in ("field", "method"):
        n = struct.unpack(">H", data[i:i+2])[0]; i += 2
        for _ in range(n):
            acc, ni, di, ac = struct.unpack(">HHHH", data[i:i+8]); i += 8
            members[kind].add(utf(ni) + ":" + utf(di) if kind == "method" else utf(ni))
            for _ in range(ac):
                l = struct.unpack(">I", data[i+2:i+6])[0]; i += 6 + l
    refs = []
    for e in cp:
        if e and e[0] in ("field", "method", "imethod"):
            owner = cname(e[1]); nat = cp[e[2]]
            refs.append((e[0], owner, utf(nat[1]), utf(nat[2])))
    return cname(this_ix), (cname(super_ix) if super_ix else None), ifaces, members, refs

def load_jar(path):
    db = {}
    with zipfile.ZipFile(path) as z:
        for n in z.namelist():
            if n.endswith(".class"):
                name, sup, ifs, mem, _ = parse_class(z.read(n))
                db[name] = (sup, ifs, mem)
    return db

def resolve(db, owner, kind, name, desc, seen=None):
    seen = seen or set()
    if owner in seen or owner not in db: return False
    seen.add(owner)
    sup, ifs, mem = db[owner]
    if kind == "field":
        if name in mem["field"]: return True
    else:
        if name + ":" + desc in mem["method"]: return True
        # signature-polymorphic / varargs not relevant here
    for p in ([sup] if sup else []) + ifs:
        if resolve(db, p, kind, name, desc, seen): return True
    return False

jar = sys.argv[1]; classes_dir = sys.argv[2]
db = load_jar(jar)
missing = {}
for root, _, files in os.walk(classes_dir):
    for f in files:
        if not f.endswith(".class"): continue
        p = os.path.join(root, f)
        _, _, _, _, refs = parse_class(open(p, "rb").read())
        for kind, owner, name, desc in refs:
            if not (owner.startswith("android/") or owner.startswith("java/") or owner.startswith("javax/")): continue
            if owner.startswith("["): continue
            if owner not in db:
                missing.setdefault(("CLASS", owner, "", ""), set()).add(p.split("classes/")[-1]); continue
            if not resolve(db, owner, kind, name, desc):
                missing.setdefault((kind, owner, name, desc), set()).add(p.split("classes/")[-1])
for k in sorted(missing):
    print(k[0], k[1] + "." + k[2] + k[3], "<-", ", ".join(sorted(missing[k]))[:160])
print("total missing:", len(missing))
