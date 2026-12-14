#!/usr/bin/env python3
"""Generate core/src/main/resources/avatar/shape_params.json from Second Life's avatar_lad.xml.

Usage:
    python3 tools/generate_shape_params.py /path/to/avatar_lad.xml [output_path]
"""

from collections import defaultdict
import json
import os
import sys
import xml.etree.ElementTree as ET

CATEGORY_MAP = {
    "shape_body": "Body",
    "dummy": "Body",
    "shape_torso": "Torso",
    "shape_legs": "Legs",
    "shape_head": "Head",
    "shape_eyes": "Eyes",
    "shape_ears": "Ears",
    "shape_nose": "Nose",
    "shape_mouth": "Mouth",
    "shape_chin": "Chin",
}

CATEGORY_ORDER = [
    "Body",
    "Torso",
    "Legs",
    "Head",
    "Eyes",
    "Ears",
    "Nose",
    "Mouth",
    "Chin",
]


def parse_vec3(raw):
    if not raw:
        return None
    parts = [float(x) for x in raw.strip().split()]
    if len(parts) != 3:
        return None
    return [round(v, 6) for v in parts]


def is_nonzero(vec):
    return vec is not None and any(abs(v) > 1e-7 for v in vec)


def parse_float(raw, fallback):
    if raw is None or raw.strip() == "":
        return fallback
    return round(float(raw.strip()), 6)


def clean_label(param_id, name, label, sex):
    if param_id == 80:
        return "Gender (Male)"
    base = (label or name or f"Param {param_id}").replace("_", " ").strip()
    if param_id == 649:
        return "Torso Muscles (Female)"
    if param_id == 678:
        return "Torso Muscles (Male)"
    return base


def generate(xml_path, out_path):
    tree = ET.parse(xml_path)
    root = tree.getroot()

    all_params = root.findall(".//param")
    by_id = defaultdict(list)
    g0_by_id = defaultdict(list)
    for p in all_params:
        pid = int(p.get("id"))
        by_id[pid].append(p)
        if p.get("group") == "0":
            g0_by_id[pid].append(p)

    g0_ids = sorted(g0_by_id.keys())
    id_to_wire = {pid: idx for idx, pid in enumerate(g0_ids)}

    # 1. Wire params (all 249 unique group="0" entries in ID-sorted order)
    wire_params = []
    for pid in g0_ids:
        p = g0_by_id[pid][0]
        vmin = parse_float(p.get("value_min"), 0.0)
        vmax = parse_float(p.get("value_max"), 1.0)
        vdef_raw = p.get("value_default")
        vdef = parse_float(vdef_raw, 0.0)
        vdef = max(vmin, min(vmax, vdef))
        entry = {
            "wireIndex": id_to_wire[pid],
            "id": pid,
            "min": vmin,
            "max": vmax,
            "default": vdef,
        }
        sex = p.get("sex")
        if sex in ("male", "female"):
            entry["sex"] = sex
        wearable = p.get("wearable")
        if wearable:
            entry["wearable"] = wearable
        wire_params.append(entry)

    # 2. Editable shape sliders (all 83 unique group="0" wearable="shape" entries)
    sliders_raw = []
    for pid in g0_ids:
        shape_elems = [p for p in g0_by_id[pid] if p.get("wearable") == "shape"]
        if not shape_elems:
            continue
        p = shape_elems[0]
        eg = p.get("edit_group") or "shape_body"
        cat = CATEGORY_MAP.get(eg, "Body")
        vmin = parse_float(p.get("value_min"), 0.0)
        vmax = parse_float(p.get("value_max"), 1.0)
        vdef = max(vmin, min(vmax, parse_float(p.get("value_default"), 0.0)))
        span = vmax - vmin
        def_norm = round((vdef - vmin) / span, 6) if span > 1e-7 else 0.5
        entry = {
            "id": pid,
            "wireIndex": id_to_wire[pid],
            "label": clean_label(pid, p.get("name"), p.get("label"), p.get("sex")),
            "category": cat,
            "editGroup": eg,
            "defaultNormalized": max(0.0, min(1.0, def_norm)),
        }
        sex = p.get("sex")
        if sex in ("male", "female"):
            entry["sex"] = sex
        sliders_raw.append(entry)

    cat_rank = {c: i for i, c in enumerate(CATEGORY_ORDER)}
    sliders = sorted(
        sliders_raw,
        key=lambda s: (cat_rank.get(s["category"], 99), s["wireIndex"]),
    )

    # Helper to find param metadata for any id
    def param_meta(pid):
        elems = by_id.get(pid, [])
        if not elems:
            return 0.0, 1.0, 0.0, None
        p = elems[0]
        vmin = parse_float(p.get("value_min"), 0.0)
        vmax = parse_float(p.get("value_max"), 1.0)
        vdef = max(vmin, min(vmax, parse_float(p.get("value_default"), 0.0)))
        sex = p.get("sex") if p.get("sex") in ("male", "female") else None
        return vmin, vmax, vdef, sex

    # 3. Collect skeleton morphs and volume morphs for all param IDs
    skeleton_morphs = {}
    volume_morphs = {}

    for pid, elems in sorted(by_id.items()):
        bones = []
        seen_bones = set()
        vols = []
        seen_vols = set()
        sex = None
        for p in elems:
            if p.get("sex") in ("male", "female") and sex is None:
                sex = p.get("sex")
            ps = p.find("param_skeleton")
            if ps is not None:
                for b in ps.findall("bone"):
                    bname = b.get("name")
                    sc = parse_vec3(b.get("scale"))
                    off = parse_vec3(b.get("offset"))
                    if not is_nonzero(sc) and not is_nonzero(off):
                        continue
                    key = (
                        bname,
                        tuple(sc) if is_nonzero(sc) else None,
                        tuple(off) if is_nonzero(off) else None,
                    )
                    if key in seen_bones:
                        continue
                    seen_bones.add(key)
                    b_entry = {"name": bname}
                    if is_nonzero(sc):
                        b_entry["scale"] = sc
                    if is_nonzero(off):
                        b_entry["offset"] = off
                    bones.append(b_entry)
            pm = p.find("param_morph")
            if pm is not None:
                for vm in pm.findall("volume_morph"):
                    vname = vm.get("name")
                    sc = parse_vec3(vm.get("scale"))
                    pos = parse_vec3(vm.get("pos"))
                    if not is_nonzero(sc) and not is_nonzero(pos):
                        continue
                    key = (
                        vname,
                        tuple(sc) if is_nonzero(sc) else None,
                        tuple(pos) if is_nonzero(pos) else None,
                    )
                    if key in seen_vols:
                        continue
                    seen_vols.add(key)
                    v_entry = {"name": vname}
                    if is_nonzero(sc):
                        v_entry["scale"] = sc
                    if is_nonzero(pos):
                        v_entry["pos"] = pos
                    vols.append(v_entry)

        if bones:
            entry = {"paramId": pid, "bones": bones}
            if sex:
                entry["sex"] = sex
            skeleton_morphs[pid] = entry
        if vols:
            entry = {"paramId": pid, "volumes": vols}
            if sex:
                entry["sex"] = sex
            volume_morphs[pid] = entry

    # 4. Collect param_driver -> driven mappings for all group="0" params that reach skeleton/volume morphs
    drivers = []
    relevant_targets = set(skeleton_morphs.keys()) | set(volume_morphs.keys())
    reachable_targets = set()

    for pid in g0_ids:
        if pid in relevant_targets:
            reachable_targets.add(pid)
        for p in g0_by_id[pid]:
            pd = p.find("param_driver")
            if pd is None:
                continue
            pmin = parse_float(p.get("value_min"), 0.0)
            pmax = parse_float(p.get("value_max"), 1.0)
            seen_driven = set()
            for d in pd.findall("driven"):
                did = int(d.get("id"))
                if did not in relevant_targets or did in seen_driven:
                    continue
                seen_driven.add(did)
                reachable_targets.add(did)
                dmin, dmax, ddef, dsex = param_meta(did)
                min1 = parse_float(d.get("min1"), pmin)
                max1 = parse_float(d.get("max1"), pmax)
                max2 = parse_float(d.get("max2"), max1)
                min2 = parse_float(d.get("min2"), max1)
                entry = {
                    "driverId": pid,
                    "drivenId": did,
                    "min1": min1,
                    "max1": max1,
                    "max2": max2,
                    "min2": min2,
                    "drivenMin": dmin,
                    "drivenMax": dmax,
                    "drivenDefault": ddef,
                }
                if dsex:
                    entry["drivenSex"] = dsex
                drivers.append(entry)

    # Filter skeleton_morphs and volume_morphs to those reachable from group="0"
    used_skeleton_morphs = [
        skeleton_morphs[pid] for pid in sorted(skeleton_morphs) if pid in reachable_targets
    ]
    used_volume_morphs = [
        volume_morphs[pid] for pid in sorted(volume_morphs) if pid in reachable_targets
    ]

    output = {
        "schemaVersion": 1,
        "wireParamCount": len(wire_params),
        "categories": CATEGORY_ORDER,
        "wireParams": wire_params,
        "sliders": sliders,
        "drivers": drivers,
        "skeletonMorphs": used_skeleton_morphs,
        "volumeMorphs": used_volume_morphs,
    }

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(output, f, indent=2, sort_keys=False)
        f.write("\n")

    # Summary verification
    mface_bones = {
        b["name"]
        for sm in used_skeleton_morphs
        for b in sm["bones"]
        if b["name"].startswith("mFace")
    }
    vols = {v["name"] for vm in used_volume_morphs for v in vm["volumes"]}
    print(f"Wrote {out_path}")
    print(f"  wireParams:     {len(wire_params)}")
    print(f"  sliders:        {len(sliders)}")
    print(f"  drivers:        {len(drivers)}")
    print(f"  skeletonMorphs: {len(used_skeleton_morphs)} (mFace* joints: {len(mface_bones)})")
    print(f"  volumeMorphs:   {len(used_volume_morphs)} (collision volumes: {len(vols)})")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("Usage: generate_shape_params.py <avatar_lad.xml> [output.json]", file=sys.stderr)
        sys.exit(1)
    xml_in = sys.argv[1]
    json_out = (
        sys.argv[2]
        if len(sys.argv) >= 3
        else os.path.join(
            os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
            "core",
            "src",
            "main",
            "resources",
            "avatar",
            "shape_params.json",
        )
    )
    generate(xml_in, json_out)
