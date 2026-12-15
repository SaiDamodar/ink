"""Mirror of Compass.project/track maths. Run: python3 tools/compass_test.py"""
import math
def project(c, r, p):
    d = max(math.hypot(p[0]-c[0], p[1]-c[1]), 1e-3); return (c[0]+r*(p[0]-c[0])/d, c[1]+r*(p[1]-c[1])/d)
def norm(a): return (a + 180) % 360 - 180
c, r = (100, 50), 200
for p in [(400, 50), (100, -300), (101, 50), (-5, 77)]:
    q = project(c, r, p); assert abs(math.hypot(q[0]-c[0], q[1]-c[1]) - r) < 1e-3
sweep, last = 0, 0
for a in range(10, 400, 10):      # full lap crossing the +-180 seam
    ang = math.degrees(math.atan2(*reversed([x-y for x, y in zip(project(c, r, (c[0]+300*math.cos(math.radians(a)), c[1]+300*math.sin(math.radians(a)))), c)])))
    sweep += norm(ang - last); last = ang
assert abs(sweep - 390) < 1e-6, sweep
print("ok")
