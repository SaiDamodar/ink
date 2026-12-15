"""Mirror of Selection.kt frame maths (Android Matrix post-concat order). Run: python3 tools/frame_test.py"""
import math
def mat_mul(a, b): return [[sum(a[i][k] * b[k][j] for k in range(3)) for j in range(3)] for i in range(3)]
def T(x, y): return [[1, 0, x], [0, 1, y], [0, 0, 1]]
def R(deg):
    r = math.radians(deg); c, s = math.cos(r), math.sin(r); return [[c, -s, 0], [s, c, 0], [0, 0, 1]]
def S(x, y): return [[x, 0, 0], [0, y, 0], [0, 0, 1]]
def post(m, n): return mat_mul(n, m)          # Android postConcat: M' = N · M
def apply(m, p): return (m[0][0] * p[0] + m[0][1] * p[1] + m[0][2], m[1][0] * p[0] + m[1][1] * p[1] + m[1][2])
class Frame:
    def __init__(s, cx, cy, w, h, ang): s.cx, s.cy, s.w, s.h, s.ang = cx, cy, w, h, ang
    def toWorld(s, lx, ly):
        r = math.radians(s.ang); c, sn = math.cos(r), math.sin(r); return (s.cx + lx * c - ly * sn, s.cy + lx * sn + ly * c)
    def toLocal(s, x, y):
        r = math.radians(s.ang); c, sn = math.cos(r), math.sin(r); dx, dy = x - s.cx, y - s.cy; return (dx * c + dy * sn, -dx * sn + dy * c)
    def cornerLocal(s, k): return ((s.w / 2 if k in (1, 2) else -s.w / 2), (s.h / 2 if k >= 2 else -s.h / 2))
    def corners(s): return [s.toWorld(*s.cornerLocal(k)) for k in range(4)]
    def matrixTo(s, o):
        m = T(-s.cx, -s.cy); m = post(m, R(-s.ang)); m = post(m, S(o.w / s.w, o.h / s.h)); m = post(m, R(o.ang)); return post(m, T(o.cx, o.cy))
def close(a, b, eps=1e-3): return all(abs(x - y) < eps for x, y in zip(a, b))
def resize(st, k, p, keep=False, mn=20):
    q = st.toLocal(*p); opp = st.cornerLocal((k + 2) % 4)
    w = max(mn, abs(q[0] - opp[0])); h = max(mn, abs(q[1] - opp[1]))
    if keep:
        ar = st.w / st.h
        if w / h > ar: h = w / ar
        else: w = h * ar
    lx = opp[0] + (w if q[0] >= opp[0] else -w) / 2; ly = opp[1] + (h if q[1] >= opp[1] else -h) / 2
    c = st.toWorld(lx, ly); return Frame(c[0], c[1], w, h, st.ang)
def snap(a, step=45, within=5):
    n = round(a / step) * step; return n if abs(a - n) <= within else a

# 1. the frame's own corners land on the new frame's corners (rotation + move + scale)
a = Frame(300, 400, 200, 100, 0); b = Frame(500, 450, 300, 150, 30)
m = a.matrixTo(b)
for ca, cb in zip(a.corners(), b.corners()): assert close(apply(m, ca), cb), (ca, cb)
# 2. rotating about the centre keeps the centre fixed and turns a point by exactly the angle
b = Frame(300, 400, 200, 100, 45); m = a.matrixTo(b)
assert close(apply(m, (300, 400)), (300, 400))
p = apply(m, (400, 400)); assert close(p, (300 + 100 * math.cos(math.radians(45)), 400 + 100 * math.sin(math.radians(45))))
# 3. resize on a tilted frame keeps the opposite corner where it was
t = Frame(300, 400, 200, 100, 30); moved = t.toWorld(150, 90)   # drag bottom-right outward
r = resize(t, 2, moved)
assert close(r.corners()[0], t.corners()[0]), (r.corners()[0], t.corners()[0])
assert abs(r.w - 250) < 1e-3 and abs(r.h - 140) < 1e-3 and r.ang == 30
# 4. aspect lock (images)
r = resize(Frame(0, 0, 200, 100, 0), 2, (200, 50), keep=True); assert abs(r.w / r.h - 2) < 1e-6
# 5. snapping: 43° → 45°, 38° stays, -47 → -45
assert snap(43) == 45 and snap(38) == 38 and snap(-47) == -45 and snap(92) == 90
print("frame maths OK")
