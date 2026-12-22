#!/usr/bin/env python3
"""Assembles the ShieldHero website.

Copies site/ and docs/images/, puts the newest release files in downloads/ (so the site serves them itself, no
GitHub page in between) and writes downloads.json with each file's version, size, date and SHA-256.

  python3 site/build_site.py --out _site            # CI: newest files from GitHub Releases (needs gh + GH_TOKEN)
  python3 site/build_site.py --out DIR --local      # preview: files already on this computer, no downloads
"""
import argparse, datetime, glob, hashlib, json, os, re, shutil, subprocess, sys, tarfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def run(*cmd):
    return subprocess.run(cmd, check=True, capture_output=True, text=True, cwd=ROOT).stdout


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
    out = run("gh", "release", "list", "--limit", "60", "--json", "tagName,name,publishedAt,isDraft,isPrerelease")
    return [r for r in json.loads(out) if not r["isDraft"] and not r["isPrerelease"]]


def platform_of(tag):
    return "windows" if tag.startswith("pc-v") else "linux" if tag.startswith("linux-v") else "android" if tag.startswith("v") else None


def version_of(tag):
    return re.sub(r"^(pc-|linux-)?v", "", tag)


def linux_version():
    for path in glob.glob(os.path.join(ROOT, "linux", "shieldhero", "*.py")):
        m = re.search(r'^\s*VERSION\s*=\s*["\']([^"\']+)', open(path, encoding="utf-8").read(), re.M)
        if m:
            return m.group(1)
    return "1.0"


def linux_tarball(dl):
    """The Linux app is installed from its folder (sudo ./install.sh); ship that folder as a tarball."""
    version = linux_version()
    name = "ShieldHero-Linux-%s.tar.gz" % version
    path = os.path.join(dl, name)
    skip = re.compile(r"(__pycache__|\.pyc$|/tests/|/tools/)")
    with tarfile.open(path, "w:gz") as tar:
        for base, dirs, files in os.walk(os.path.join(ROOT, "linux")):
            for f in sorted(files):
                full = os.path.join(base, f)
                rel = os.path.relpath(full, ROOT).replace(os.sep, "/")
                if skip.search(rel):
                    continue
                info = tar.gettarinfo(full, "ShieldHero-Linux-%s/%s" % (version, rel[len("linux/"):]))
                info.uid = info.gid = 0
                info.uname = info.gname = "root"
                if f.endswith(".sh"):
                    info.mode = 0o755
                with open(full, "rb") as fh:
                    tar.addfile(info, fh)
    try:
        when = run("git", "log", "-1", "--format=%cI", "--", "linux").strip()
    except Exception:
        when = datetime.datetime.now(datetime.timezone.utc).isoformat()
    return entry(path, version, when, "ShieldHero-Linux.tar.gz")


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
        apks = sorted(glob.glob(os.path.join(ROOT, "android", "release", "ShieldHero-*.apk")), key=os.path.getmtime)
        exes = sorted(glob.glob(os.path.join(ROOT, "pc", "out", "ShieldHeroPC-Setup-*.exe")), key=os.path.getmtime)
        for files, plat, stable in ((apks, "android", "ShieldHero-Android.apk"), (exes, "windows", "ShieldHero-Windows-Setup.exe")):
            if files:
                src = files[-1]
                dst = os.path.join(dl, os.path.basename(src))
                shutil.copyfile(src, dst)
                ver = re.search(r"(\d+\.\d+\.\d+)", os.path.basename(src)).group(1)
                when = datetime.datetime.fromtimestamp(os.path.getmtime(src), datetime.timezone.utc).isoformat()
                data[plat] = entry(dst, ver, when, stable)
    else:
        rels = gh_releases()
        for plat, pattern, stable in (("android", "*.apk", "ShieldHero-Android.apk"),
                                      ("windows", "*Setup*.exe", "ShieldHero-Windows-Setup.exe")):
            rel = next((r for r in rels if platform_of(r["tagName"]) == plat), None)
            if not rel:
                continue
            tmp = os.path.join(out, ".tmp-" + plat)
            run("gh", "release", "download", rel["tagName"], "--pattern", pattern, "--dir", tmp)
            files = sorted(glob.glob(os.path.join(tmp, "*")))
            if not files:
                continue
            dst = os.path.join(dl, os.path.basename(files[0]))
            shutil.move(files[0], dst)
            shutil.rmtree(tmp, ignore_errors=True)
            data[plat] = entry(dst, version_of(rel["tagName"]), rel["publishedAt"], stable)
        for r in rels[:14]:
            plat = platform_of(r["tagName"])
            if plat:
                title = re.sub(r"^ShieldHero( PC| Linux)? [\d.]+( [—-] )?", "", r["name"] or "").strip() or "Release"
                data["releases"].append({"platform": plat, "version": version_of(r["tagName"]), "title": title,
                                         "date": r["publishedAt"], "tag": r["tagName"]})

    data["linux"] = linux_tarball(dl)
    with open(os.path.join(out, "downloads.json"), "w", encoding="utf-8") as f:
        json.dump(data, f, indent=1)
    # A plain checksum file, for people who prefer sha256sum -c.
    with open(os.path.join(dl, "SHA256SUMS.txt"), "w", encoding="utf-8", newline="\n") as f:
        for plat in ("android", "windows", "linux"):
            if plat in data:
                f.write("%s  %s\n" % (data[plat]["sha256"], data[plat]["name"]))
    print("site in", out)
    for plat in ("android", "windows", "linux"):
        if plat in data:
            d = data[plat]
            print(" ", plat, d["version"], d["name"], d["size"], d["sha256"][:16])


if __name__ == "__main__":
    sys.exit(main())
