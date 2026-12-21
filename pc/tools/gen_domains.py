"""Builds data/adult-domains.txt from the Android app's built-in Adult list (one domain per line)."""
import re, sys, pathlib
src = pathlib.Path(sys.argv[1]).read_text(encoding="utf-8")
out = pathlib.Path(sys.argv[2])
i = src.index("private val extraAdultDomains = listOf(")
j = src.index("keywords = listOf(", src.index('id = "adult"'))
names = []
for d in re.findall(r'"([^"]+)"', src[i:j]):
    d = d.strip().lower()
    if d.startswith(".") or " " in d or "." not in d or d in names:
        continue  # TLD rules (.xxx) cannot be expressed in a hosts file
    names.append(d)
out.write_text("\n".join(sorted(names)) + "\n", encoding="utf-8")
print(len(names), "domains ->", out)
