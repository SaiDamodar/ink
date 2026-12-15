# Python mirror of NoteCanvas.recognise (rdp, rdpClosed, fill ratio) on synthetic wobbly shapes.
import math, random
def rdp(p, e):
    if len(p) < 3: return p
    a, b = p[0], p[-1]; L = max(math.hypot(b[0]-a[0], b[1]-a[1]), 1e-3)
    w, idx = 0, 0
    for i in range(1, len(p)-1):
        q = p[i]; d = abs((b[0]-a[0])*(a[1]-q[1]) - (a[0]-q[0])*(b[1]-a[1])) / L
        if d > w: w, idx = d, i
    return rdp(p[:idx+1], e)[:-1] + rdp(p[idx:], e) if w > e else [a, b]
def rdp_closed(p, e):
    loop = p + [p[0]]
    far = max(range(len(loop)), key=lambda i: math.hypot(loop[i][0]-loop[0][0], loop[i][1]-loop[0][1]))
    c = (rdp(loop[:far+1], e)[:-1] + rdp(loop[far:], e))[:-1]
    i = 0
    while len(c) > 3 and i < len(c):
        a, q, b = c[i-1], c[i], c[(i+1) % len(c)]
        cos = ((a[0]-q[0])*(b[0]-q[0]) + (a[1]-q[1])*(b[1]-q[1])) / max(math.hypot(a[0]-q[0], a[1]-q[1]) * math.hypot(b[0]-q[0], b[1]-q[1]), 1e-3)
        if cos < -0.9: c.pop(i)
        else: i += 1
    return c
def hull(p):
    s = sorted(set((round(x, 3), round(y, 3)) for x, y in p))
    cr = lambda o, a, b: (a[0]-o[0])*(b[1]-o[1]) - (a[1]-o[1])*(b[0]-o[0])
    lo, up = [], []
    for q in s:
        while len(lo) >= 2 and cr(lo[-2], lo[-1], q) <= 0: lo.pop()
        lo.append(q)
    for q in reversed(s):
        while len(up) >= 2 and cr(up[-2], up[-1], q) <= 0: up.pop()
        up.append(q)
    return lo[:-1] + up[:-1]
def min_rect(p):
    """smallest-area rectangle around p (any rotation): (area, angle)"""
    h = hull(p); best = (float("inf"), 0.0)
    for i in range(len(h)):
        a, b = h[i], h[(i+1) % len(h)]
        ang = math.atan2(b[1]-a[1], b[0]-a[0]); c, s = math.cos(ang), math.sin(ang)
        us = [x*c + y*s for x, y in h]; vs = [-x*s + y*c for x, y in h]
        area = (max(us)-min(us)) * (max(vs)-min(vs))
        if area < best[0]: best = (area, ang)
    return best
def classify(p):
    xs = [q[0] for q in p]; ys = [q[1] for q in p]
    diag = math.hypot(max(xs)-min(xs), max(ys)-min(ys))
    c = rdp_closed(p, 0.07*diag)
    area = abs(sum(p[i][0]*p[(i+1) % len(p)][1] - p[(i+1) % len(p)][0]*p[i][1] for i in range(len(p)))) / 2
    fill = area / min_rect(p)[0]
    return "rect" if fill >= 0.85 else "tri" if fill < 0.68 else "ellipse"
def path(corners, n=30, jit=3, start=0.5):
    pts = []
    k = len(corners); seq = corners[int(start):] + corners[:int(start)]
    for i in range(k):
        a, b = seq[i], seq[(i+1) % k]
        for t in range(n): pts.append([a[0]+(b[0]-a[0])*t/n + random.uniform(-jit, jit), a[1]+(b[1]-a[1])*t/n + random.uniform(-jit, jit)])
    s = int(n*0.4); return pts[s:] + pts[:s]        # start mid-side, like a real pen
random.seed(1); bad = 0
for trial in range(200):
    w, h = random.uniform(80, 400), random.uniform(80, 400)
    rot = math.radians(random.uniform(-35, 35))   # hand-drawn shapes are rarely square to the page
    R = lambda q: [q[0]*math.cos(rot) - q[1]*math.sin(rot), q[0]*math.sin(rot) + q[1]*math.cos(rot)]
    r = [R(q) for q in path([[0, 0], [w, 0], [w, h], [0, h]])]; rs = classify(r)
    t = [R(q) for q in path([[w/2, 0], [w, h], [0, h]])]; ts = classify(t)
    e = [[w/2 + w/2*math.cos(a/40*math.pi) + random.uniform(-3, 3), h/2 + h/2*math.sin(a/40*math.pi) + random.uniform(-3, 3)] for a in range(80)]; e = [R(q) for q in e]; es = classify(e)
    bad += (rs != "rect") + (ts != "tri") + (es != "ellipse")
    if (rs, ts, es) != ("rect", "tri", "ellipse"): print(trial, rs, ts, es)
print("misclassified", bad, "of 600"); assert bad <= 6
