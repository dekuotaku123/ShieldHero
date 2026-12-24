#!/usr/bin/env python3
"""Assembles the ShieldHero website.

Copies site/ and docs/images/, puts the newest Android APK in downloads/ (so the site serves it itself, no
GitHub page in between) and writes downloads.json with its version, size, date and SHA-256.
The ShieldHero Installer (Android 13 and newer) comes from its own installer-v* releases; until one exists, the
site simply doesn't show it.
Only the Android app is offered on the site for now; the Windows and Linux versions are shown as coming soon.

  python3 site/build_site.py --out _site            # CI: newest APK from GitHub Releases (needs gh + GH_TOKEN)
  python3 site/build_site.py --out DIR --local      # preview: APK already on this computer, no downloads
"""
import argparse, datetime, glob, hashlib, json, os, re, shutil, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def run(*cmd):
    return subprocess.run(cmd, check=True, capture_output=True, text=True, encoding="utf-8", cwd=ROOT).stdout


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def entry(path, version, when, stable):
    """downloads.json record for one file; also writes a copy under a stable name for links that never change."""
    name = os.path.basename(path)
    shutil.copyfile(path, os.path.join(os.path.dirname(path), stable))
    return {"version": version, "name": name, "file": "downloads/" + name, "stable": "downloads/" + stable,
            "size": os.path.getsize(path), "sha256": sha256(path), "date": when}


def gh_releases():
    out = run("gh", "release", "list", "--limit", "200", "--json", "tagName,name,publishedAt,isDraft,isPrerelease")
    return [r for r in json.loads(out) if not r["isDraft"] and not r["isPrerelease"]]


def platform_of(tag):
    return "installer" if tag.startswith("installer-v") else "windows" if tag.startswith("pc-v") else "linux" if tag.startswith("linux-v") else "android" if tag.startswith("v") else None


def version_of(tag):
    return re.sub(r"^(pc-|linux-|installer-)?v", "", tag)


def release_title(rel):
    """What changed, in one line: from the release name, else from the commit it was made from."""
    strip = r"^ShieldHero( Android| PC| Linux)? [\d.]+\s*[:—-]?\s*"
    title = re.sub(strip, "", rel["name"] or "").strip()
    if not title:
        try:
            title = re.sub(strip, "", run("git", "log", "-1", "--format=%s", rel["tagName"])).strip()
        except subprocess.CalledProcessError:
            title = ""
    return title[:1].upper() + title[1:] if title else "Release"


PLATFORMS = (("android", "*.apk", "ShieldHero-Android.apk"), ("installer", "*.apk", "ShieldHero-Installer.apk"))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--local", action="store_true", help="use release files already on disk (no downloads)")
    args = ap.parse_args()
    out = os.path.abspath(args.out)
    if os.path.exists(out):   # empty it (the folder itself may be in use, e.g. by a preview server)
        for name in os.listdir(out):
            full = os.path.join(out, name)
            shutil.rmtree(full) if os.path.isdir(full) else os.remove(full)
    shutil.copytree(os.path.join(ROOT, "site"), out, ignore=shutil.ignore_patterns("build_site.py", "*.md"), dirs_exist_ok=True)
    shutil.copytree(os.path.join(ROOT, "docs", "images"), os.path.join(out, "images"))
    dl = os.path.join(out, "downloads")
    os.makedirs(dl)
    data = {"generated": datetime.datetime.now(datetime.timezone.utc).isoformat(), "releases": []}

    if args.local:
        def apks(prefix):
            return sorted(glob.glob(os.path.join(ROOT, "android", "release", prefix + "[0-9]*.apk")), key=os.path.getmtime)
        for files, plat, stable in ((apks("ShieldHero-"), "android", "ShieldHero-Android.apk"),
                                    (apks("ShieldHero-Installer-"), "installer", "ShieldHero-Installer.apk")):
            if files:
                src = files[-1]
                dst = os.path.join(dl, os.path.basename(src))
                shutil.copyfile(src, dst)
                ver = re.search(r"(\d+\.\d+\.\d+)", os.path.basename(src)).group(1)
                when = datetime.datetime.fromtimestamp(os.path.getmtime(src), datetime.timezone.utc).isoformat()
                data[plat] = entry(dst, ver, when, stable)
    else:
        rels = gh_releases()
        for plat, pattern, stable in PLATFORMS:
            rel = next((r for r in rels if platform_of(r["tagName"]) == plat), None)
            if not rel:
                continue
            tmp = os.path.join(out, ".tmp-" + plat)
            try:
                run("gh", "release", "download", rel["tagName"], "--pattern", pattern, "--dir", tmp)
            except subprocess.CalledProcessError as e:
                if plat != "installer":
                    raise
                # Optional extra: a problem with it must not stop the site from being published.
                print("warning: installer left out:", (e.stderr or "").strip(), file=sys.stderr)
                continue
            files = sorted(glob.glob(os.path.join(tmp, "*")))
            if not files:
                continue
            dst = os.path.join(dl, os.path.basename(files[0]))
            shutil.move(files[0], dst)
            shutil.rmtree(tmp, ignore_errors=True)
            data[plat] = entry(dst, version_of(rel["tagName"]), rel["publishedAt"], stable)
        for r in [r for r in rels if platform_of(r["tagName"]) == "android"][:14]:
            title = release_title(r)
            data["releases"].append({"platform": "android", "version": version_of(r["tagName"]), "title": title,
                                     "date": r["publishedAt"], "tag": r["tagName"]})

    with open(os.path.join(out, "downloads.json"), "w", encoding="utf-8") as f:
        json.dump(data, f, indent=1)
    # A plain checksum file, for people who prefer sha256sum -c.
    with open(os.path.join(dl, "SHA256SUMS.txt"), "w", encoding="utf-8", newline="\n") as f:
        for plat in ("android", "installer"):
            if plat in data:
                f.write("%s  %s\n" % (data[plat]["sha256"], data[plat]["name"]))
    print("site in", out)
    for plat in ("android", "installer"):
        if plat in data:
            d = data[plat]
            print(" ", plat, d["version"], d["name"], d["size"], d["sha256"][:16])


if __name__ == "__main__":
    sys.exit(main())
