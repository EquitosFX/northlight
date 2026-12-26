"""When the screen stops changing, from a film of Skyfall starting: a line of how far each moment is from the end."""
import subprocess, sys

W, H = 160, 90
raw = subprocess.run(
    ["ffmpeg", "-v", "error", "-i", sys.argv[1], "-vsync", "passthrough", "-vf", f"scale={W}:{H},format=gray", "-f", "rawvideo", "-"],
    capture_output=True).stdout
times = subprocess.run(
    ["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "frame=best_effort_timestamp_time", "-of", "csv=p=0", sys.argv[1]],
    capture_output=True, text=True).stdout.replace(",", " ").split()
size = W * H
frames = [raw[i:i + size] for i in range(0, len(raw) - size + 1, size)]
if not frames:
    print("no frames")
    sys.exit()


def far(a, b):
    """Share of the picture that differs."""
    return sum(1 for x, y in zip(a, b) if abs(x - y) > 12) / size


last = frames[-1]
first = next((i for i, f in enumerate(frames) if far(f, frames[0]) > 0.05), 0)
t0 = float(times[first]) if first < len(times) else 0.0
steps, said = [], None
settled = 0.0
for f, t in zip(frames, times):
    d = far(f, last)
    ms = (float(t) - t0) * 1000
    if d > 0.02:
        settled = ms
    if ms >= 0 and (said is None or abs(d - said) > 0.03):
        steps.append(f"{ms:.0f}:{d * 100:.0f}%")
        said = d
print(f"within 2% of how it ends up {settled:.0f} ms after opening ({len(frames)} frames)  " + " ".join(steps[:40]))
