#!/usr/bin/env python3
"""Verify and identify Arcade ROM .zip files against the official Libretro/FBNeo DAT XML."""

import argparse
import os
import sys
import xml.etree.ElementTree as ET
import zipfile
from collections import defaultdict

BASE_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_DAT = os.path.join(BASE_DIR, "tools", "fbneo_arcade.dat")
DEFAULT_ROMS = os.path.join(BASE_DIR, "roms")


def load_dat(dat_path: str):
    games = {}
    crc_index = defaultdict(list)
    bios_sets = {}

    for event, elem in ET.iterparse(dat_path, events=("end",)):
        if elem.tag != "game":
            continue
        name = elem.attrib.get("name", "")
        is_bios = elem.attrib.get("isbios") == "yes"
        cloneof = elem.attrib.get("cloneof", "")
        romof = elem.attrib.get("romof", "")
        desc_el = elem.find("description")
        desc = desc_el.text if desc_el is not None and desc_el.text else name

        # Non-merged required ROM CRCs (exclude nodump)
        own_crcs = set()
        all_crcs = set()
        for r in elem.findall("rom"):
            if r.attrib.get("status") == "nodump":
                continue
            crc = r.attrib.get("crc", "").lower()
            if not crc:
                continue
            all_crcs.add(crc)
            if not r.attrib.get("merge"):
                own_crcs.add(crc)

        info = {
            "name": name,
            "desc": desc,
            "is_bios": is_bios,
            "cloneof": cloneof,
            "romof": romof,
            "own_crcs": own_crcs,
            "all_crcs": all_crcs,
        }
        games[name] = info
        if is_bios:
            bios_sets[name] = all_crcs
        else:
            for c in all_crcs:
                crc_index[c].append(name)
        elem.clear()

    return games, crc_index, bios_sets


def load_local_bios_crcs(roms_dir: str, bios_sets: dict):
    found = {}
    for sub in ("arcade", "mame", ""):
        folder = os.path.join(roms_dir, sub) if sub else roms_dir
        if not os.path.isdir(folder):
            continue
        for fn in os.listdir(folder):
            if not fn.lower().endswith(".zip"):
                continue
            stem = fn[:-4].lower()
            if stem in bios_sets and stem not in found:
                p = os.path.join(folder, fn)
                try:
                    with zipfile.ZipFile(p) as z:
                        found[stem] = {f"{i.CRC:08x}" for i in z.infolist()}
                except Exception:
                    pass
    return found


def check_zip_against_game(zip_crcs: set, game_info: dict, local_bios: dict, games: dict):
    required = set(game_info["all_crcs"])
    # Resolve root BIOS (for clones like kof99fd -> romof=kof99 -> romof=neogeo)
    bios_name = game_info["romof"]
    seen = set()
    while bios_name and bios_name in games and not games[bios_name]["is_bios"] and bios_name not in seen:
        seen.add(bios_name)
        bios_name = games[bios_name]["romof"]

    if bios_name in games and games[bios_name]["is_bios"]:
        bios_crcs = local_bios.get(bios_name, set())
        bios_required = required & games[bios_name]["all_crcs"]
        game_required = required - games[bios_name]["all_crcs"]
        # For Neo Geo, FBNeo accepts any valid regional BIOS + sm1/sfix/000-lo, not all 40+ unibios variants
        if bios_name == "neogeo":
            core_neogeo = {"94416d67", "c2ea0cfd", "5a86cff2", "91b64be3"}
            missing_bios = core_neogeo - (zip_crcs | bios_crcs)
        else:
            missing_bios = bios_required - (zip_crcs | bios_crcs)
        missing_game = game_required - zip_crcs
    else:
        missing_bios = set()
        missing_game = required - zip_crcs
    return missing_game, missing_bios


def inspect_folder(roms_dir: str, dat_path: str, apply_fix: bool = False):
    print(f"Loading official FBNeo DAT: {dat_path} ...")
    games, crc_index, bios_sets = load_dat(dat_path)
    print(f"Loaded {len(games)} FBNeo entries ({len(bios_sets)} BIOS sets).\n")
    local_bios = load_local_bios_crcs(roms_dir, bios_sets)
    print(f"Local BIOS detected: {sorted(local_bios.keys())}\n")

    targets = []
    for sub in ("arcade", "mame"):
        folder = os.path.join(roms_dir, sub)
        if not os.path.isdir(folder):
            continue
        for fn in sorted(os.listdir(folder)):
            if not fn.lower().endswith(".zip"):
                continue
            stem = fn[:-4].lower()
            if stem in bios_sets:
                continue
            targets.append((sub, fn, os.path.join(folder, fn)))

    rename_plan = []
    for sub, fn, path in targets:
        stem = fn[:-4].lower()
        try:
            with zipfile.ZipFile(path) as z:
                zip_crcs = {f"{i.CRC:08x}" for i in z.infolist() if not i.is_dir()}
        except Exception as e:
            print(f"[BAD ZIP] {sub}/{fn}: {e}")
            continue

        # 1. Exact check against current filename in FBNeo DAT
        if stem in games:
            mg, mb = check_zip_against_game(zip_crcs, games[stem], local_bios, games)
            if not mg and not mb:
                print(f"[OK FBNeo]      {sub}/{fn:26s} -> {games[stem]['desc']}")
                continue
            if not mg and mb:
                print(
                    f"[NEED BIOS]     {sub}/{fn:26s} -> {games[stem]['desc']} (missing BIOS: {games[stem]['romof']})"
                )
                continue

        # 2. Search best CRC32 match across ALL FBNeo games (including clones!)
        scores = defaultdict(int)
        for c in zip_crcs:
            for gname in crc_index.get(c, ()):
                scores[gname] += 1

        if not scores:
            print(f"[NO FBNeo CRC]  {sub}/{fn:26s} (files={len(zip_crcs)}, not in FBNeo DAT — MAME-only or NeoRAGEx dump)")
            continue

        ranked = sorted(
            scores.items(),
            key=lambda kv: (
                len(check_zip_against_game(zip_crcs, games[kv[0]], local_bios, games)[0]) == 0,
                kv[1],
                -len(games[kv[0]]["all_crcs"]),
            ),
            reverse=True,
        )
        best_name, matched_cnt = ranked[0]
        best = games[best_name]
        mg, mb = check_zip_against_game(zip_crcs, best, local_bios, games)

        if not mg and not mb:
            note = f"EXACT MATCH as '{best_name}.zip' ({best['desc']})"
            print(f"[RENAME->OK]    {sub}/{fn:26s} -> {note}")
            if best_name != stem:
                rename_plan.append((sub, fn, path, best_name + ".zip", best["desc"]))
        else:
            # Check if it's a split clone (matches own_crcs of a clone, missing parent ROMs)
            own_missing = (best["own_crcs"] - zip_crcs) if best["own_crcs"] else mg
            if best["cloneof"] and not own_missing:
                print(
                    f"[SPLIT CLONE]   {sub}/{fn:26s} -> '{best_name}' ({best['desc']}) — parent '{best['cloneof']}.zip' 필요"
                )
            else:
                print(
                    f"[PARTIAL/MISMATCH] {sub}/{fn:22s} -> closest '{best_name}' ({best['desc']}), matched {matched_cnt}, missing {len(mg)} game ROMs / {len(mb)} BIOS"
                )

    if apply_fix and rename_plan:
        print("\nApplying safe renames (100% CRC-verified FBNeo matches):")
        for sub, old_fn, old_path, new_fn, desc in rename_plan:
            new_path = os.path.join(os.path.dirname(old_path), new_fn)
            if os.path.exists(new_path):
                print(f"  SKIP {sub}/{old_fn} -> {new_fn} (target already exists)")
                continue
            os.rename(old_path, new_path)
            os.chmod(new_path, 0o644)
            print(f"  RENAMED {sub}/{old_fn} -> {sub}/{new_fn} ({desc})")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dat", default=DEFAULT_DAT)
    ap.add_argument("--roms", default=DEFAULT_ROMS)
    ap.add_argument("--fix", action="store_true", help="Rename 100% CRC-verified misnamed zips")
    args = ap.parse_args()
    inspect_folder(args.roms, args.dat, apply_fix=args.fix)


if __name__ == "__main__":
    main()
