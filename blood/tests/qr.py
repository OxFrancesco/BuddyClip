"""Reads `buddyclip pair` from stdin, redraws its code as a picture for a real scanner.
Usage: buddyclip pair | qr.py out.pbm && zbarimg -q --raw out.pbm"""
import re, sys

rows = []
for line in sys.stdin.read().splitlines():
    if "\x1b[30;107m" not in line:
        continue
    cells = re.sub(r"\x1b\[[0-9;]*m", "", line)
    rows.append([c in "█▀" for c in cells])
    rows.append([c in "█▄" for c in cells])
k = 6
with open(sys.argv[1], "w") as f:
    f.write(f"P1\n{len(rows[0]) * k} {len(rows) * k}\n")
    for row in rows:
        for _ in range(k):
            f.write(" ".join("1" if c else "0" for c in row for _ in range(k)) + "\n")
