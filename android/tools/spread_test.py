#!/usr/bin/env python3
"""Mirror of NoteCanvas spread maths (offX/offY/pageAtLay/world<->layout). Run: python3 tools/spread_test.py"""
import math
PAGE_W, PAGE_H, GUT = 1000.0, 1414.0, 40.0
def off(p): return ((p % 2) * (PAGE_W + GUT), (p // 2 - p) * PAGE_H)
def page_at_lay(lx, ly, pages):
    row = min(max(math.floor(ly / PAGE_H), 0), (pages - 1) // 2)
    return min(row * 2 + (1 if lx > PAGE_W + GUT / 2 else 0), pages - 1)
def to_lay(wx, wy, pages):
    p = min(max(math.floor(wy / PAGE_H), 0), pages - 1); ox, oy = off(p); return wx + ox, wy + oy
def to_world(lx, ly, pages):
    p = page_at_lay(lx, ly, pages); ox, oy = off(p); return lx - ox, ly - oy, p
def lay_y(wy):
    p = max(math.floor(wy / PAGE_H), 0); return (p // 2) * PAGE_H + wy - p * PAGE_H
def world_y(ly):
    r = max(math.floor(ly / PAGE_H), 0); return r * 2 * PAGE_H + ly - r * PAGE_H

for pages in (1, 2, 5, 6):
    for p in range(pages):
        ox, oy = off(p)
        assert ox == (p % 2) * (PAGE_W + GUT) and oy == (p // 2 - p) * PAGE_H
        for fx, fy in ((0, 0), (500, 700), (999, 1413), (1, 1412)):
            wx, wy = fx, p * PAGE_H + fy
            lx, ly = to_lay(wx, wy, pages)
            assert (lx, ly) == (fx + (p % 2) * (PAGE_W + GUT), (p // 2) * PAGE_H + fy), (p, fx, fy)
            assert page_at_lay(lx, ly, pages) == p
            bx, by, bp = to_world(lx, ly, pages)
            assert bp == p and abs(bx - wx) < 1e-3 and abs(by - wy) < 1e-3
        if p % 2 == 0:  # scroll-y helpers round-trip on left (even) pages
            assert abs(world_y(lay_y(p * PAGE_H + 123)) - (p * PAGE_H + 123)) < 1e-3
# gutter -> nearest page: midline splits left/right
assert page_at_lay(PAGE_W + 10, 100, 4) == 0 and page_at_lay(PAGE_W + GUT - 10, 100, 4) == 1
assert page_at_lay(PAGE_W + GUT / 2, 100, 4) == 0 and page_at_lay(PAGE_W + GUT / 2 + .1, 100, 4) == 1
# outside: clamped to existing pages; missing right page in last row -> last page
assert page_at_lay(-50, -50, 5) == 0 and page_at_lay(5000, 99999, 5) == 4 and page_at_lay(1500, 2 * PAGE_H + 5, 5) == 4
assert page_at_lay(-1, 99999, 6) == 4 and page_at_lay(2000, 99999, 6) == 5
print("spread_test ok")
