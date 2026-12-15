"""Mirror of InkColors.kt adaptInk (and server.py's adapt_ink). Highlighter exemption is app-side only."""
import colorsys

def readable(rgb, paper_dark):
    lin = lambda v: v / 255 / 12.92 if v / 255 <= 0.04045 else ((v / 255 + 0.055) / 1.055) ** 2.4
    y = 0.2126 * lin(rgb[0]) + 0.7152 * lin(rgb[1]) + 0.0722 * lin(rgb[2])
    return y >= 0.1 if paper_dark else y <= 0.3

def adapt_ink(argb, paper_dark):
    a = argb >> 24 & 0xff; rgb = (argb >> 16 & 0xff, argb >> 8 & 0xff, argb & 0xff)
    h, l, s = colorsys.rgb_to_hls(*(v / 255 for v in rgb))
    l2 = 1 - l if ((l < 0.5) if paper_dark else (l > 0.5)) else l
    if l2 == l and readable(rgb, paper_dark): return argb
    for _ in range(21):
        out = tuple(round(v * 255) for v in colorsys.hls_to_rgb(h, l2, s))
        if readable(out, paper_dark): break
        l2 = min(1, max(0, l2 + (0.03 if paper_dark else -0.03)))
    return a << 24 | out[0] << 16 | out[1] << 8 | out[2]

def hls(c): return colorsys.rgb_to_hls((c >> 16 & 0xff) / 255, (c >> 8 & 0xff) / 255, (c & 0xff) / 255)

assert adapt_ink(0xFFFFFFFF, False) == 0xFF000000
assert adapt_ink(0xFF000000, True) == 0xFFFFFFFF
lg = adapt_ink(0xFF90EE90, False); h0, l0, _ = hls(0x90EE90); h1, l1, _ = hls(lg)
assert l1 < 0.5 and abs(h1 - h0) * 360 <= 2, (hex(lg), l1, h1 - h0)
nv = adapt_ink(0xFF000080, True); assert hls(nv)[1] > 0.5 and abs(hls(nv)[0] - hls(0x000080)[0]) * 360 <= 2
for dark in (False, True): assert adapt_ink(0xFFFF0000, dark) == 0xFFFF0000
assert adapt_ink(0x80FFFFFF, False) >> 24 == 0x80   # alpha kept
assert adapt_ink(0xFFFFFFFF, True) == 0xFFFFFFFF and adapt_ink(0xFF000000, False) == 0xFF000000
for dark in (False, True):   # contrast floor: saturated mids stay readable, hue kept
    for c in (0xFFFFFF00, 0xFF0000FF, 0xFF00FF00, 0xFF00FFFF):
        o = adapt_ink(c, dark); assert readable((o >> 16 & 0xff, o >> 8 & 0xff, o & 0xff), dark), (hex(c), dark, hex(o))
        assert abs(hls(o)[0] - hls(c)[0]) * 360 <= 3, (hex(c), hex(o))
g_dark, g_light = adapt_ink(0xFF006400, True), adapt_ink(0xFF006400, False)   # dark green: light green on black, itself on white
assert hls(g_dark)[1] > 0.5 and g_light == 0xFF006400
print("adapt_test ok")
