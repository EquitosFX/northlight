"""How many times over each dot of the screen is painted, from two pictures of the same still screen: as it is,
and with Android's own overdraw colours on (a tint by how many times over)."""
import sys
import numpy
from PIL import Image

if sys.argv[1] == "same":
    one, two = (numpy.asarray(Image.open(p).convert("RGB"), dtype=int) for p in sys.argv[2:4])
    apart = numpy.abs(one - two).max(axis=2)
    rows, columns = numpy.where(apart > 8)
    where = f", between {columns.min()},{rows.min()} and {columns.max()},{rows.max()}" if len(rows) else ""
    print(f"looks: {sys.argv[2]}: {(apart > 2).mean() * 100:.2f}% of dots differ at all, {(apart > 8).mean() * 100:.2f}% to be seen{where}")
    sys.exit()

# Android's tints, laid over the picture: once is untinted, then twice, three, four, five and more times.
TINTS = [None, (0, 0, 255, 0x2F), (0, 255, 0, 0x2F), (255, 0, 0, 0x3F), (255, 0, 0, 0x7F)]

plain = numpy.asarray(Image.open(sys.argv[1]).convert("RGB"), dtype=float)
tinted = numpy.asarray(Image.open(sys.argv[2]).convert("RGB"), dtype=float)
away = []
for tint in TINTS:
    if tint is None:
        expected = plain
    else:
        a = tint[3] / 255
        expected = plain * (1 - a) + numpy.array(tint[:3]) * a
    away.append(numpy.abs(tinted - expected).sum(axis=2))
away = numpy.stack(away)
times = away.argmin(axis=0) + 1
unsure = (away.min(axis=0) > 40).mean() * 100
shares = [(times == n).mean() * 100 for n in range(1, 6)]
print(f"{times.mean():.2f} times on average; " + ", ".join(f"{n}{'+' if n == 5 else ''}x {s:.0f}%" for n, s in enumerate(shares, 1)) + f" (unsure of {unsure:.0f}%)")
