package home.sai.ink.lg

/*
 * AGSL (Android Graphics Shading Language, API 33+) ports of the Liquid Glass fragment shaders.
 *
 *  - GLASS: engine.ts FRAGMENT (the shader behind Button, Button Group, Card, Badge, Tabs lens, popups ...).
 *  - CONTROL: controls/glass/runtime.ts FRAGMENT (Switch, Checkbox, RangeSlider).
 *
 * The math and every constant are the source's. What had to change for AGSL is listed in
 * docs/LIQUID_GLASS_PORT.md ("GLSL -> AGSL changes"): texture()/textureLod() -> uBack.eval(px) (+ a small gather for the
 * mip level), gl_FragCoord (origin top-left here), fwidth() (constant 1.25 device px), smoothstep() with reversed edges
 * (own `sstep`), dim() overloads (dim1/dim3), a local named `refract` (bendAmt), local array initialisers, `layout(std140)`
 * block (plain uniforms), the frost's own pass (FROST_PASS) and the front/around textures.
 *
 * AGSL has no preprocessor, so feature blocks are cut from this text by [LgShaders.source] (`//@B{ ... //@B}` is kept only
 * when droplets/blob are on, `//@!B{` only when they are off, same for N = cohesion neighbours). Lean variants compile
 * faster and run cheaper: Button/Card/Badge/Group use the lean one.
 */
object LgShaders {
    /** Variants. `blob`: droplets + melted blob (uDrop, uDrops, uBlob*). `near`: COHESION neighbours (uNear*). */
    data class Variant(val blob: Boolean = false, val near: Boolean = false) {
        val key get() = "glass" + (if (blob) "+blob" else "") + (if (near) "+near" else "")
    }

    val LEAN = Variant()
    val ALL = Variant(blob = true, near = true)
    val NEAR = Variant(near = true)
    val BLOB = Variant(blob = true)

    /** Every AGSL program the engine owns, for the startup self-check. */
    fun all(): List<Pair<String, String>> = listOf(
        LEAN.key to source(LEAN), NEAR.key to source(NEAR), BLOB.key to source(BLOB), ALL.key to source(ALL), "control" to CONTROL,
    )

    fun source(v: Variant): String {
        val out = StringBuilder(GLASS.length)
        // Stack of "this block is kept" flags.
        val keep = ArrayList<Boolean>()
        for (line in GLASS.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("//@")) {
                val tag = t.substring(3)
                if (tag.endsWith("{")) {
                    val name = tag.dropLast(1)
                    val neg = name.startsWith("!")
                    val on = if (name.removePrefix("!") == "B") v.blob else v.near
                    keep.add(if (neg) !on else on)
                } else if (tag.endsWith("}")) keep.removeAt(keep.size - 1)
                continue
            }
            if (keep.all { it }) out.append(line).append('\n')
        }
        return out.toString()
    }

    private fun decl(type: String, names: String) = names.trim().split(Regex("\\s+")).joinToString("\n") { "uniform $type $it;" }

    private val PRELUDE = """
uniform shader uBack;
${decl("vec2", "uSize uOffset uLayer uCenter uHalf uLightDir")}
${decl("float", "uUnit uDevicePx uRadius uBevel uBodyX uBand uFieldRadius")}
${decl("vec4", "uCorners uFieldCorners")}
${decl("float", "uRim uCaustic uInner uTopRefl uTopBase uRimWidth uFresnel")}
${decl("float", "uShadow uShadowSoft uShadowOffset uShadowFlush")}
${decl("float", "uLightMix uEdgeClear")}
${decl("vec3", "uSurface uColor uBorder")}
${decl("float", "uBorderWidth uBorderAlpha uOutlineWidth")}
uniform vec4 uOutline;
${decl("float", "uTextured uRefract uMag uDisp uBlurCenter uBlurEdge uBlurShift uFrost uFrostBlur uFrostMix")}
${decl("float", "uFrostEdge uSaturation uBendCurve uEdgeBand")}
uniform vec2 uRadial;
uniform vec4 uBezel;
uniform float uBezelShine;
uniform vec4 uGlow;
uniform vec2 uGlowHalo;
uniform float uGlowBlob;
uniform vec4 uLight;
uniform float uCssPx;
uniform float uReach;
uniform float uFrostDx;
uniform vec4 uMirror;
uniform vec4 uSeen;
uniform vec2 uBounce;
uniform float uFall;
uniform float uSoft;
uniform vec2 uUnder;
//@B{
uniform vec3 uDrop;
uniform vec4 uDrops[4];
uniform float uDropCount;
uniform vec4 uBlob;
uniform vec2 uBlobShape;
uniform vec2 uBlobNeck;
uniform vec2 uBlobFade;
uniform vec4 uBlobMat;
uniform vec4 uBlobLine;
uniform vec4 uBlobLook;
//@B}
//@N{
uniform float uNearCount;
uniform vec4 uNear[4];
uniform vec4 uNearShape[4];
uniform vec4 uNearTint[4];
uniform vec4 uNearLine[4];
uniform vec4 uNearLook[4];
uniform vec4 uNearShade[4];
uniform vec4 uNearMirror[4];
uniform vec4 uNearGlow[4];
uniform vec4 uNearLight[4];
uniform vec2 uNearPair[4];
uniform float uNearFade;
//@N}

// Reversed-edge smoothstep is undefined in GLSL/SPIR-V; the source relies on the formula, so write it out.
float sstep(float a, float b, float x) {
  float t = clamp((x - a) / (b - a), 0.0, 1.0);
  return t * t * (3.0 - 2.0 * t);
}

// design units (canvas space) -> pixel in the glass layer. The source clamps the uv to 0.0005..0.9995 of the canvas.
vec2 toPx(vec2 d) {
  vec2 q = d * uUnit;
  return clamp(q, uSize * 0.0005, uSize * 0.9995) + uOffset;
}
// The backdrop at a point. `lod` is a mip level in the source; here a 4-tap gather as wide as that mip texel
// (a bilinear tap already covers 2 px, so the taps sit a quarter of the level's width off the point).
vec3 backdrop(vec2 st, float lod) {
  vec2 s = toPx(st);
  vec4 c = uBack.eval(s);
  if (lod > 0.25) {
    float o = 0.25 * pow(2.0, lod);
    vec4 c1 = uBack.eval(s + vec2(o, o));
    vec4 c2 = uBack.eval(s + vec2(-o, o));
    vec4 c3 = uBack.eval(s + vec2(o, -o));
    vec4 c4 = uBack.eval(s + vec2(-o, -o));
    c = (c1 + c2 + c3 + c4) * 0.25;
  }
  return c.rgb + (1.0 - c.a) * uSurface;
}
// What surrounds the glass (the source's uAround picture): here the same capture, one tap at a point of the canvas
// (design units, may lie up to uReach outside the canvas). Where the capture is empty it is the surface colour.
vec3 around(vec2 d, float spread) {
  vec2 s = clamp(d * uUnit + uOffset, vec2(0.5), uLayer - vec2(0.5));
  vec4 c = uBack.eval(s);
  return c.rgb + (1.0 - c.a) * uSurface;
}
// Frosted glass. The source gathers 32 taps of mip levels. Here the layer was blurred beforehand (gaussian, the card's
// `blur` px) by a nested GraphicsLayer, so the frost is one read of it.
vec3 frostRead(vec2 p) {
  // (uFrostDx, added for popups: the blurred copy of the capture sits uFrostDx px to the right of the sharp one in the same
  // layer, so one glass can read both, as the kit's body and blob do. 0 = the layer is the frost itself, as before.)
  vec4 c = uBack.eval(toPx(p) + vec2(uFrostDx, 0.0));
  return c.rgb + (1.0 - c.a) * uSurface;
}
// The sharp bend: the backdrop at p pushed by bend, its colours split slightly.
vec3 bent(vec2 p, vec2 bend, float split, float lod) {
  return vec3(
    backdrop(p + bend * (1.0 + split), lod).r,
    backdrop(p + bend, lod).g,
    backdrop(p + bend * (1.0 - split), lod).b);
}
float roundRect(vec2 p, vec2 b, float r) {
  vec2 q = abs(p) - b + r;
  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}
// The body: a rounded box with a radius of its own in each corner.
float bodyRect(vec2 p, vec4 r) {
  return roundRect(p, uHalf, p.x < 0.0 ? (p.y < 0.0 ? r.x : r.w) : (p.y < 0.0 ? r.y : r.z));
}
float melt(float a, float b, float k) {
  float h = clamp(0.5 + 0.5 * (a - b) / k, 0.0, 1.0);
  return mix(a, b, h) - k * h * (1.0 - h);
}
//@B{
// The glass shape: a pill body, smoothly unioned with a separating droplet.
float bodyShape(vec2 p) {
  float body = bodyRect(p - vec2(uBodyX, 0.0), uCorners);
  if (uDrop.y > 0.0) {
    float d = length(p - vec2(uDrop.x, 0.0)) - uDrop.y;
    float k = max(uDrop.z, 1e-3);
    float h = clamp(0.5 + 0.5 * (d - body) / k, 0.0, 1.0);
    body = mix(d, body, h) - k * h * (1.0 - h);
  }
  // A row of droplets: each melts into the body and the droplets before it, so they leave as a chain.
  for (int i = 0; i < 4; i++) {
    if (float(i) >= uDropCount) break;
    body = melt(length(p - uDrops[i].xy) - uDrops[i].z, body, max(uDrops[i].w, 1e-3));
  }
  return body;
}
// ...and with the optional second box (uBlobShape.y = its bridge softness, 0 = none).
float blobSoft(vec2 p) {
  float k = uBlobShape.y;
  if (uBlobNeck.y > 0.0) {
    float n = (p.x - uBlobNeck.x) / uBlobNeck.y;
    // A peaked falloff: as the softness drops, the bridge thins into a thread before it breaks.
    k *= exp(0.2 - sqrt(n * n + 0.04));
  }
  // On a small body the bridge belongs to the side that faces the second box.
  if (uBlobFade.x > 0.0) {
    float back = sstep(-uHalf.y, -uHalf.y + 2.0 * uHalf.y * max(uBlobFade.y, 0.01), p.y * sign(uBlob.y));
    k *= mix(1.0, back, uBlobFade.x);
  }
  return max(k, 1e-3);
}
//@B}
//@!B{
float bodyShape(vec2 p) {
  return bodyRect(p - vec2(uBodyX, 0.0), uCorners);
}
//@!B}
// The glass's own shape: the body, its droplet and its blob.
float selfShape(vec2 p) {
  float s = bodyShape(p);
//@B{
  if (uBlobShape.y <= 0.0) return s;
  return melt(roundRect(p - uBlob.xy, uBlob.zw, uBlobShape.x), s, blobSoft(p));
//@B}
//@!B{
  return s;
//@!B}
}
// The shape: its own, melted into every glass within reach (COHESION).
float shape(vec2 p) {
  float s = selfShape(p);
//@N{
  for (int i = 0; i < 4; i++) {
    if (float(i) >= uNearCount) break;
    s = melt(roundRect(p - uNear[i].xy, uNear[i].zw, uNearShape[i].x), s, max(uNearShape[i].z, 1e-3));
  }
//@N}
  return s;
}
// What casts the drop shadow: the body alone once a blob has a glass of its own.
float caster(vec2 p) {
//@B{
  return uBlobShape.y > 0.0 && uBlobLine.z > 0.5 ? bodyShape(p) : shape(p);
//@B}
//@!B{
  return shape(p);
//@!B}
}
// The body with corners at least as round as the bend is deep (see uBand in main).
float field(vec2 p) {
  float f = bodyRect(p - vec2(uBodyX, 0.0), uFieldCorners);
//@B{
  if (uBlobShape.y > 0.0) f = melt(roundRect(p - uBlob.xy, uBlob.zw, uBlobShape.x), f, blobSoft(p));
//@B}
//@N{
  for (int i = 0; i < 4; i++) {
    if (float(i) >= uNearCount) break;
    f = melt(roundRect(p - uNear[i].xy, uNear[i].zw, uNearShape[i].y), f, max(uNearShape[i].z, 1e-3));
  }
//@N}
  return f;
}
// The reference darkens linear colour; on sRGB values the same factor is k^(1/2.2).
float dim1(float k) { return pow(clamp(k, 0.0, 1.0), 1.0 / 2.2); }
vec3 dim3(vec3 k) { return pow(clamp(k, vec3(0.0), vec3(1.0)), vec3(1.0 / 2.2)); }
float height(vec2 p, float bevel) {
  float t = pow(clamp(-shape(p) / bevel, 0.0, 1.0), 1.0 / 1.4);
  return sqrt(1.0 - (1.0 - t) * (1.0 - t));
}
// Radial bend (the SVG card's): towards the centre, strongest at the rim, fading over the half size.
float radialRatio(float d) {
  return clamp(1.0 - abs(d) / (min(uHalf.x, uHalf.y) * uEdgeBand / 0.35), 0.0, 1.0);
}
vec2 radialBend(vec2 q, float d) {
  vec2 c = q - vec2(uBodyX, 0.0);
  float k = pow(radialRatio(d), uBendCurve) * sstep(1.5 * uCssPx, -0.5 * uCssPx, d);
  return -c / max(length(c), 1e-4) * k * uRadial;
}
"""

    private val MAIN = """
half4 main(float2 fragCoord) {
  // The glass layer is the canvas plus uReach of room on every side (the mirror reads that far); outside the canvas: nothing.
  vec2 px = fragCoord - uOffset;
  if (px.x < 0.0 || px.y < 0.0 || px.x > uSize.x || px.y > uSize.y) return half4(0.0);
  vec2 local = px / uUnit - uCenter;
  float dist = shape(local);

  float side = -1.0;
  float share = 1.0;
  float mine = dist;
  float nearTotal = 1.0;
  float scale = 1.0;
  float bevel = uBevel;
  float bendAmt = uRefract;
  float blurShift = uBlurShift;
  float shadowAmount = uShadow;
  float shadowSoft = uShadowSoft;
  float shadowOffset = uShadowOffset;
  float ny = local.y / uHalf.y;
  float nx = (local.x - uBodyX) / uHalf.x;
  float ly = local.y;
  vec2 lightDir = uLightDir;
  vec3 lineColor = uBorder;
  float lineAlpha = step(1e-4, uBorderWidth) * uBorderAlpha;
  float lineWidth = uBorderWidth;
  vec3 mirrorShape = vec3(uMirror.z, uReach, uSoft);
  float glowNear = 0.0;
  float lightNear = 0.0;
  float ownLight = 1.0;
//@N{
  float nearT[4];
  float nearD[4];
  for (int i = 0; i < 4; i++) { nearT[i] = 0.0; nearD[i] = 0.0; }
  if (uNearCount > 0.0) {
    mine = selfShape(local);
    float nearest = 1e9;
    float sumScale = 1.0;
    float sumBevel = uBevel;
    float sumRefract = uRefract;
    vec3 sumShadow = vec3(uShadow, uShadowSoft, uShadowOffset);
    vec3 sumPlace = vec3(ny, nx, ly);
    vec2 sumDir = uLightDir;
    vec3 sumLine = uBorder * lineAlpha;
    float sumAlpha = lineAlpha;
    float sumWidth = uBorderWidth * lineAlpha;
    vec3 sumMirror = mirrorShape;
    float apartAll = 0.0;
    float glowJoined = 0.0;
    float lightJoined = 0.0;
    for (int i = 0; i < 4; i++) {
      if (float(i) >= uNearCount) break;
      float d = roundRect(local - uNear[i].xy, uNear[i].zw, uNearShape[i].x);
      nearD[i] = d;
      nearest = min(nearest, d);
      // How far this point has gone over to the neighbour: 0 to 1 across the bridge's softness.
      float t = clamp(0.5 + (mine - d) / max(uNearShape[i].z, 1e-3), 0.0, 1.0);
      nearT[i] = t;
      float r = t / max(1.0 - t, 1e-4);
      nearTotal += r;
      vec4 n = uNear[i];
      sumScale += r * uNearShade[i].w;
      sumBevel += r * uNearShape[i].w;
      sumRefract += r * uNearLook[i].x;
      sumShadow += r * uNearShade[i].xyz;
      sumPlace += r * vec3((local.y - n.y) / n.w, (local.x - n.x) / n.z, local.y - n.y);
      sumDir += r * vec2(cos(uNearLook[i].w), sin(uNearLook[i].w));
      float a = uNearLine[i].w;
      sumLine += r * a * uNearLine[i].rgb;
      sumAlpha += r * a;
      sumWidth += r * a * uNearLook[i].z;
      sumMirror += r * uNearMirror[i].xyz;
      // The light of a press on either glass: shared while they are apart, all of it once joined.
      float join = uNearPair[i].y * exp(-max(d - mine, 0.0) / max(uHalf.y * uNearFade, 0.5));
      float apart = r * (1.0 - join);
      apartAll += apart;
      vec2 gd = (local - uNearGlow[i].xy) / max(uNearGlow[i].z, 1.0);
      float glow = uNearGlow[i].w * exp(-dot(gd, gd));
      float light = uNearLight[i].w * max(1.0 - length(local - uNearLight[i].xy) / max(uNearLight[i].z, 1e-3), 0.0);
      glowNear += apart * glow;
      lightNear += apart * light;
      glowJoined += join * glow;
      lightJoined += join * light;
    }
    side = mine - nearest;
    share = clamp(0.5 - side / (4.0 * uDevicePx), 0.0, 1.0);
    // Lengths built into the look (in design units) follow the shared design unit.
    scale = sumScale / nearTotal;
    bevel = sumBevel / nearTotal;
    bendAmt = sumRefract / nearTotal;
    blurShift = uBlurShift + log2(max(scale, 1e-3));
    shadowAmount = sumShadow.x / nearTotal;
    shadowSoft = sumShadow.y / nearTotal;
    shadowOffset = sumShadow.z / nearTotal;
    ny = sumPlace.x / nearTotal;
    nx = sumPlace.y / nearTotal;
    ly = sumPlace.z / nearTotal;
    if (dot(sumDir, sumDir) > 1e-6) lightDir = normalize(sumDir);
    lineAlpha = sumAlpha / nearTotal;
    if (sumAlpha > 1e-4) {
      lineColor = sumLine / sumAlpha;
      lineWidth = sumWidth / sumAlpha;
    }
    mirrorShape = sumMirror / nearTotal;
    glowNear = glowNear / nearTotal + glowJoined;
    lightNear = lightNear / nearTotal + lightJoined;
    ownLight = 1.0 - apartAll / nearTotal;
  }
//@N}

  // Drop shadow: tight + ambient, kept near the glass, faded before the canvas edge.
  float vFade = sstep(-0.1, 0.9, ny) * 0.92 + 0.08;
  float outside = mix(sstep(-4.0 * scale, 14.0 * scale, dist), 1.0, uShadowFlush);
  float nearSh = 1.0 - sstep(-6.0 * scale, shadowSoft, caster(local - vec2(0.0, shadowOffset)));
  float farSh = 1.0 - sstep(-10.0 * scale, shadowSoft * 1.5, caster(local - vec2(0.0, shadowOffset * 1.6)));
  float border = min(min(px.x, px.y), min(uSize.x - px.x, uSize.y - px.y));
  float sh = clamp((nearSh + farSh) * shadowAmount * vFade * outside, 0.0, 0.85) * sstep(0.0, 14.0, border);
  vec4 outsideCol = vec4(0.0, 0.0, 0.0, 1.0 - dim1(1.0 - sh));

  // Glow: its strength here. It stays inside the glass unless a halo is asked for.
  float glowAt = 0.0;
  if (uGlow.w > 0.0) {
    vec2 gd = (local - uGlow.xy) / max(uGlow.z, 1.0);
    glowAt = uGlow.w * exp(-dot(gd, gd));
    if (uGlowHalo.x > 0.5) {
//@B{
      float edgeDist = uGlowHalo.x > 1.5 ? roundRect(local - uBlob.xy, uBlob.zw, uBlobShape.x) : bodyRect(local - vec2(uBodyX, 0.0), uCorners);
//@B}
//@!B{
      float edgeDist = bodyRect(local - vec2(uBodyX, 0.0), uCorners);
//@!B}
      float halo = glowAt * uGlowHalo.y * exp(-max(edgeDist, 0.0) / 28.0) * sstep(0.0, 14.0, border);
      float pageL = max(dot(uSurface, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
      float pageMax = max(max(uSurface.r, uSurface.g), uSurface.b);
      float coverH = clamp((pow(pageL, 1.0 / (1.0 + halo)) / pageL - 1.0) * pageMax / max(1.0 - pageMax, 1e-3), 0.0, 1.0);
      outsideCol = vec4(uSurface / max(pageMax, 1e-3) * coverH, coverH + outsideCol.a * (1.0 - coverH));
    }
  }

  // Outside the glass the shadow (and the halo) is the whole pixel.
  // fwidth(dist) is not available in AGSL: one device px is uDevicePx design units, times ~1.25 for the gradient's direction.
  float aa = max(1.25 * uDevicePx, 1e-4);
  float mask = 1.0 - sstep(-aa, aa, dist);
  float cover = 1.0;
//@N{
  if (uNearCount > 0.0) {
    outsideCol *= share;
    float fade = 4.0 * uCssPx;
    for (int i = 0; i < 4; i++) {
      if (float(i) >= uNearCount) break;
      float s = mine - nearD[i];
      if (uNearPair[i].x > 0.5) cover *= step(s, fade + 2.0 * uDevicePx);
      else cover *= sstep(fade, -fade, s);
    }
    if (cover <= 0.0) return half4(outsideCol * (1.0 - mask));
  }
//@N}
  if (mask <= 0.0) return half4(outsideCol);

  // The lighting belongs to the body. A melted blob takes none of it.
//@B{
  float lit = 1.0;
  if (uBlobShape.y > 0.0) lit = 1.0 - sstep(-2.0, 8.0, bodyRect(local - vec2(uBodyX, 0.0), uCorners));
  float own = (1.0 - lit) * uBlobLine.z;
  float frostCover = mix(uFrost, uBlobMat.x, own);
  float frostBlur = mix(uFrostBlur, uBlobMat.y, own);
  float bendCurve = mix(uBendCurve, uBlobMat.z, own);
  float edgeBand = mix(uEdgeBand, uBlobMat.w, own);
//@B}
//@!B{
  float lit = 1.0;
  float own = 0.0;
  float frostCover = uFrost;
  float frostBlur = uFrostBlur;
  float bendCurve = uBendCurve;
  float edgeBand = uEdgeBand;
//@!B}

  // Surface normal from the bevel height field.
  float e = 1.25 * scale;
  float h = height(local, bevel);
  vec2 grad = vec2(height(local + vec2(e, 0.0), bevel) - h, height(local + vec2(0.0, e), bevel) - h) / e;
  vec3 normal = normalize(vec3(-grad * 42.0 * scale, 1.0));
  float depth = clamp(1.0 - h, 0.0, 1.0);
  float edge = 1.0 - sstep(0.0, bevel * edgeBand, -dist);
  vec2 dir = normalize(vec2(shape(local + vec2(e, 0.0)) - dist, shape(local + vec2(0.0, e)) - dist) + 1e-6);

  vec3 glass;
  if (uTextured > 0.5 && uBezel.x > 0.0) {
    // Bezel bend (Glisse's optics, MIT).
    float fd = field(local);
    vec2 way = normalize(vec2(field(local + vec2(e, 0.0)) - fd, field(local + vec2(0.0, e)) - fd) + 1e-6);
    float x = clamp(-dist / uBezel.x, 0.0, 1.0);
    float pull = uBezel.y * (1.0 - sqrt((2.0 - x) * x));
    vec2 middle = uCenter + vec2(uBodyX, 0.0);
    vec2 base = middle + (local - vec2(uBodyX, 0.0)) / uBezel.z - way * pull;
    vec2 spread = way * pull * uBezel.w;
    bool split = dot(spread, spread) * uUnit * uUnit >= 0.04;
    if (frostBlur > 0.0) {
      glass = split
        ? vec3(frostRead(base + spread * 0.7778).r, frostRead(base).g, frostRead(base - spread * 0.7778).b)
        : frostRead(base);
    } else if (split) {
      // Seven readings along the bend: red weighted to the far end, blue to the near, green between.
      float wide = max(log2(max(length(spread) * uUnit / 3.0, 1.0)), 0.0);
      vec3 a = backdrop(base + spread, wide);
      vec3 b = backdrop(base + spread * 0.6667, wide);
      vec3 c = backdrop(base + spread * 0.3333, wide);
      vec3 d = backdrop(base, wide);
      vec3 f = backdrop(base - spread * 0.3333, wide);
      vec3 g = backdrop(base - spread * 0.6667, wide);
      vec3 k = backdrop(base - spread, wide);
      glass = vec3(
        (a.r + b.r * 0.6667 + c.r * 0.3333) * 0.5,
        (b.g * 0.3333 + c.g * 0.6667 + d.g + f.g * 0.6667 + g.g * 0.3333) / 3.0,
        (f.b * 0.3333 + g.b * 0.6667 + k.b) * 0.5);
    } else {
      glass = backdrop(base, 0.0);
    }
    if (uSaturation != 1.0) glass = max(mix(vec3(dot(glass, vec3(0.2126, 0.7152, 0.0722))), glass, uSaturation), 0.0);
  } else if (uTextured > 0.5 && (uRadial.x > 0.0 || uRadial.y > 0.0)) {
    // Radial bend, then frost: the old SVG card's rim.
    float sharpLod = max(uBlurShift, 0.0);
    if (uFrostBlur > 0.0) {
      // (The frost is the pre-blurred layer; the source masks taps outside the glass, here the rim keeps what the blur gathered.)
      vec3 frost = frostRead(uCenter + local + radialBend(local, dist));
      glass = uFrostMix < 1.0 ? mix(bent(uCenter + local, radialBend(local, dist), uDisp * 0.35, sharpLod), frost, uFrostMix) : frost;
    } else {
      glass = bent(uCenter + local, radialBend(local, dist), uDisp * 0.35, sharpLod);
    }
    if (uSaturation != 1.0) glass = max(mix(vec3(dot(glass, vec3(0.2126, 0.7152, 0.0722))), glass, uSaturation), 0.0);
  } else if (uTextured > 0.5) {
    // Refraction: magnify the middle, bend inwards at the rim, split colours slightly.
    float bendEdge = edge;
    vec2 bendDir = dir;
    if (uBand > 0.0) {
      float fd = field(local);
      bendDir = normalize(vec2(field(local + vec2(e, 0.0)) - fd, field(local + vec2(0.0, e)) - fd) + 1e-6);
      bendEdge = 1.0 - sstep(0.0, uBand, -fd);
    }
    vec2 magnified = local / (uMag * h + 1.0);
    vec2 bend = -bendDir * bendAmt * pow(bendEdge, bendCurve);
    float split = uDisp * 0.35 * (1.0 - own);
    float lod = max(mix(uBlurCenter, uBlurEdge, pow(bendEdge, 1.3)) + blurShift, 0.0);
    vec2 at = uCenter + magnified;
    if (frostBlur > 0.0) {
      vec3 frost = frostRead(at + bend);
      glass = uFrostMix < 1.0 ? mix(bent(at, bend, split, lod), frost, uFrostMix) : frost;
    } else {
      glass = bent(at, bend, split, lod);
    }
    // Vibrancy: what shows through, more (or less) saturated; a blob's own glass has its own.
//@B{
    float vivid = mix(uSaturation, uBlobLook.w, own);
//@B}
//@!B{
    float vivid = uSaturation;
//@!B}
    if (vivid != 1.0) glass = max(mix(vec3(dot(glass, vec3(0.2126, 0.7152, 0.0722))), glass, vivid), 0.0);
  } else {
    // Tinted glass: its own colour in the middle, thinning towards the rim.
    glass = mix(uSurface, uColor, 1.0 - edge * uEdgeClear);
  }

  // Top reflection.
  float top = ((1.0 - sstep(-0.05, 0.75, ny)) * (1.0 - nx * 0.12) * uTopRefl * 0.6 + uTopBase) * lit;
  vec3 topDim = dim3(1.0 - vec3(1.0, 1.0, 0.72) * top);
  glass *= topDim;
  vec3 seenThrough = glass;

  // Frosted resting state: a still lens is the flat highlight colour.
//@B{
  glass = mix(glass, mix(uColor, uBlobLook.rgb, own), frostCover * step(0.5, uTextured));
//@B}
//@!B{
  glass = mix(glass, uColor, frostCover * step(0.5, uTextured));
//@!B}
  float mirrorShare = 1.0;
//@N{
  if (uNearCount > 0.0) {
    vec3 sumLook = glass;
    float sumW = 1.0;
    float sumMirrors = 1.0;
    for (int i = 0; i < 4; i++) {
      if (float(i) >= uNearCount) break;
      bool clearNear = uNearLook[i].y > 0.5;
      float t = clearNear == (uTextured > 0.5) ? nearT[i] : (clearNear ? 0.0 : min(1.0, 2.0 * nearT[i]));
      float w = t / max(1.0 - t, 1e-4);
      vec3 look = clearNear ? mix(seenThrough, uNearTint[i].rgb, uNearTint[i].a) : mix(uSurface, uNearTint[i].rgb, 1.0 - edge * uEdgeClear) * topDim;
      sumLook += w * look;
      sumW += w;
      sumMirrors += w * uNearMirror[i].w;
    }
    glass = sumLook / sumW;
    mirrorShare = sumMirrors / sumW;
    for (int i = 0; i < 4; i++) {
      if (float(i) >= uNearCount) break;
      mirrorShare *= 1.0 - 4.0 * nearT[i] * (1.0 - nearT[i]);
    }
  }
//@N}

  // Inner shading: just inside the rim, a wide band on the left, a deep ring.
  float up = clamp(-dir.y, 0.0, 1.0);
  float right = clamp(dir.x, 0.0, 1.0);
  float left = clamp(-dir.x, 0.0, 1.0);
  float down = clamp(dir.y, 0.0, 1.0);
  float inner = uInner * lit;
  float innerBand = sstep(bevel * -0.19, bevel * -0.024, dist);
  glass *= dim1(1.0 - innerBand * (up + left * 0.6 + right * 0.3 + down * 0.15) * inner * 2.2);
  float deepBand = sstep(bevel * -0.73, bevel * -0.13, dist);
  glass *= dim1(1.0 - deepBand * left * inner * 2.0);
  float hx = (dist + bevel * 0.45) / (bevel * 0.26);
  float ring = exp(-hx * hx);
  glass *= dim1(1.0 - ring * (right * 0.9 + up * 0.5 + left * 0.4 + down * 0.3) * inner * 1.5);

  // Rim light + fresnel; leans a little towards the cursor when there is one.
  float fresnel = pow(clamp(1.0 - normal.z, 0.0, 1.0), 6.0);
  float rimW = max(uDevicePx * 1.1, scale) * uRimWidth;
  float rimLine = 1.0 - sstep(0.0, rimW * 1.6, abs(dist + rimW * 1.8));
  float fall = exp(-(ly / (30.0 * scale)) * (ly / (30.0 * scale)));
  float studio = right * right * fall * 0.9 + down * down * 0.2 + left * left * 0.55;
  float lightCos = dot(dir, lightDir);
  float facing = clamp(lightCos, 0.0, 1.0);
  float away = clamp(-lightCos, 0.0, 1.0);
  float aimed = facing * facing * 0.9 + away * away * 0.55;
  float lean = uLightMix * 0.4;
  float rimDir = mix(studio, aimed, lean);
  float front = mix(right, facing, lean);
  float back = mix(left, away, lean);
  // What this point of the glass mirrors (the bevel is a curved mirror; see the source comments).
  float into = clamp(-dist / mirrorShape.x, 0.0, 1.0);
  float look = mirrorShape.y * (1.0 - into);
  vec2 rimAt = uCenter + local - dir * dist;
  vec2 across = vec2(-dir.y, dir.x) * mirrorShape.z * 0.7;
  bool mirrors = uMirror.x + uMirror.y > 0.0 && into < 1.0;
  float inside = min(uHalf.x, uHalf.y);
  vec3 seen = vec3(0.0);
  vec3 under = mirrors ? vec3(0.0) : uSurface;
  if (uMirror.x + uMirror.y > 0.0) {
    for (int i = 0; i < 3; i++) {
      float ahead = look * (0.4 + 0.3 * float(i));
      float seenW = i == 0 ? uSeen.x : (i == 1 ? uSeen.y : uSeen.z);
      vec2 at = rimAt + dir * ahead;
      seen += (around(at, mirrorShape.z) * 0.4 + around(at + across, mirrorShape.z) * 0.3 + around(at - across, mirrorShape.z) * 0.3) * seenW;
      if (mirrors) {
        vec2 below = rimAt - dir * min(ahead, inside);
        under += (around(below, mirrorShape.z) * 0.4 + around(below + across, mirrorShape.z) * 0.3 + around(below - across, mirrorShape.z) * 0.3) * seenW;
      }
    }
  }
  vec3 lies = abs(under - uSurface);
  under = mix(uSurface, under, sstep(uUnder.x, uUnder.y, max(max(lies.r, lies.g), lies.b)));
  // The light is white where it lands; the far side and the bottom take the colour of what bounces back.
  float seenMax = max(max(seen.r, seen.g), seen.b);
  vec3 bounce = mix(vec3(1.0), seen / max(seenMax, 1e-3), sstep(0.08, 0.5, seenMax) * uBounce.y);
  vec3 rimCol = mix(vec3(1.0), bounce, down * 0.6);
  rimCol = mix(rimCol, bounce * uBounce.x, back * 0.85);
  glass += rimCol * (rimLine * rimDir * uRim + fresnel * front * uFresnel * step(0.001, uRim)) * lit;

  // Reflection: the rim mirrors what differs from what the glass lies on.
  vec3 differs = (seen - under) * uSeen.w;
  float much = max(max(abs(differs.r), abs(differs.g)), abs(differs.b));
  vec3 hue = differs / max(much, 1e-4);
  much = min(much, 1.0);
  float band = pow(1.0 - into, uFall) * uMirror.y * sstep(0.0, rimW * 1.8, -dist);
  float mirror = min(lit * max(rimLine * uMirror.x, band), 1.0) * much * mirrorShare;
  glass *= 1.0 - max(-hue, 0.0) * mirror * uMirror.w;
  glass += max(clamp(under + hue, 0.0, 1.0) - glass, 0.0) * mirror;

  // Glow: light let in at one point, fading smoothly with distance.
//@B{
  float glassL = max(dot(glass, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
  float glowHere = glowAt * mix(uGlowBlob, 1.0, lit);
//@B}
//@!B{
  float glassL = max(dot(glass, vec3(0.2126, 0.7152, 0.0722)), 1e-4);
  float glowHere = glowAt;
//@!B}
//@N{
  if (uNearCount > 0.0) glowHere = glowHere * ownLight + glowNear;
//@N}
  glass *= pow(glassL, 1.0 / (1.0 + glowHere)) / glassL;

  // Pointer light (LIGHT): white laid over the glass, strongest where the press landed.
  float white = uLight.w > 0.0 ? uLight.w * max(1.0 - length(local - uLight.xy) / max(uLight.z, 1e-3), 0.0) : 0.0;
//@N{
  if (uNearCount > 0.0) white = white * ownLight + lightNear;
//@N}
  if (white > 0.0) glass = mix(glass, vec3(1.0), min(white, 1.0));

  // Caustic: warm light gathering inside the bottom edge.
  glass += vec3(1.0, 0.92, 0.86) * sstep(0.72, 0.98, depth) * down * uCaustic * lit;

  // Bordered body (outline buttons): a flat line just inside the edge.
  glass = mix(glass, lineColor, sstep(-lineWidth - aa, -lineWidth + aa, dist) * lineAlpha);
  // An outline on the very edge, over that line.
  if (uOutlineWidth > 0.0) glass = mix(glass, uOutline.rgb, sstep(-uOutlineWidth - aa, -uOutlineWidth + aa, dist) * uOutline.a);
  // The light on a bezel's rim (Glisse's, as iOS draws it).
  if (uBezelShine > 0.0) {
    float toLight = abs(dir.x + dir.y);
    float along = max(-dist, 0.0) / (1.22 * uCssPx * sqrt(max(1.0, toLight)));
    if (along < 1.0) glass = mix(glass, vec3(1.0), uBezelShine * pow(min(1.0, toLight), 1.5) * (1.0 - pow(along, 1.5)));
  }
  // ...and the line of a blob with its own glass, in its own shade.
//@B{
  glass = mix(glass, vec3(uBlobLine.w), sstep(-uBlobLine.x - aa, -uBlobLine.x + aa, dist) * uBlobLine.y * own);
//@B}
  vec4 col = mix(outsideCol, vec4(clamp(glass, vec3(0.0), vec3(1.0)), 1.0), mask * cover);
  return half4(col);
}
"""

    /** engine.ts FRAGMENT as AGSL (all features; [source] cuts the variants). */
    val GLASS: String = PRELUDE + MAIN

    /**
     * controls/glass/runtime.ts FRAGMENT as AGSL. `uBack` is the control's own back layer (track, fill, labels; the source's
     * bg canvas), `uFront` its crisp foreground. Kept statement for statement; the layers are read through eval().
     * The `Lens` uniform block is plain uniforms; `vUv * uSize` is `fragCoord`.
     */
    val CONTROL = """
uniform shader uBack;
uniform shader uFront;
${decl("vec2", "uSize uCenter uStretch uHalf uShift uLightDir")}
${decl("float", "uUnit uRadius uBevel uRefract uMag uDisp uBlurC uBlurE uBlurShift uTopRefl uFrost uInner uLightMix uDevicePx uRim uCaustic uLensOn uFgHide uShSoft uShOff uShOp")}
${decl("vec3", "uSurface uFrostCenter uFrostEdge")}
uniform vec4 uLight;

float sstep(float a, float b, float x) {
  float t = clamp((x - a) / (b - a), 0.0, 1.0);
  return t * t * (3.0 - 2.0 * t);
}
// Mip level -> a 4-tap gather of that texel's width (see LgShaders GLASS backdrop()).
vec4 backLod(vec2 st, float lod) {
  vec2 s = st * uSize;
  if (lod > 0.25) {
    float o = 0.25 * pow(2.0, lod);
    return (uBack.eval(s + vec2(o, o)) + uBack.eval(s + vec2(-o, o)) + uBack.eval(s + vec2(o, -o)) + uBack.eval(s + vec2(-o, -o))) * 0.25;
  }
  return uBack.eval(s);
}

half4 main(float2 fragCoord) {
  vec2 px = fragCoord;
  vec2 vUv = vec2(px.x / uSize.x, px.y / uSize.y);
  vec2 p = px / vec2(uUnit);
  vec4 base = uBack.eval(px);

  // The lens: this pixel from its centre, and how far outside its edge (negative inside)
  vec2 local = (p - uCenter) / uStretch;
  vec2 q = abs(local) - uHalf + vec2(uRadius);
  float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadius;

  // Surface normal from the bevel height field (0 at the rim, 1 across the flat middle)
  vec2 qH = abs(local) - uHalf + vec2(uRadius);
  float h = sqrt(1.0 - pow(1.0 - pow(clamp(-((length(max(qH, 0.0)) + min(max(qH.x, qH.y), 0.0)) - uRadius) / uBevel, 0.0, 1.0), 0.7142857142857143), 2.0));
  vec2 qHx = abs(local + vec2(1.25, 0.0)) - uHalf + vec2(uRadius);
  vec2 qHy = abs(local + vec2(0.0, 1.25)) - uHalf + vec2(uRadius);
  float hxv = sqrt(1.0 - pow(1.0 - pow(clamp(-((length(max(qHx, 0.0)) + min(max(qHx.x, qHx.y), 0.0)) - uRadius) / uBevel, 0.0, 1.0), 0.7142857142857143), 2.0));
  float hyv = sqrt(1.0 - pow(1.0 - pow(clamp(-((length(max(qHy, 0.0)) + min(max(qHy.x, qHy.y), 0.0)) - uRadius) / uBevel, 0.0, 1.0), 0.7142857142857143), 2.0));
  vec3 normal = normalize(vec3(-(vec2(hxv - h, hyv - h) / vec2(1.25)) * vec2(42.0), 1.0));
  float depth = clamp(1.0 - h, 0.0, 1.0);
  float edge = sstep(uBevel * 0.35, 0.0, -dist);
  vec2 qDx = abs(local + vec2(1.25, 0.0)) - uHalf + vec2(uRadius);
  vec2 qDy = abs(local + vec2(0.0, 1.25)) - uHalf + vec2(uRadius);
  vec2 sdfDir = normalize(vec2((length(max(qDx, 0.0)) + min(max(qDx.x, qDx.y), 0.0)) - uRadius - dist, (length(max(qDy, 0.0)) + min(max(qDy.x, qDy.y), 0.0)) - uRadius - dist));

  // Refraction with chromatic dispersion; the layers are read where nothing was drawn as the surface the control sits on
  vec2 refr = -((sdfDir * vec2(uRefract)) * vec2(pow(edge, 1.6)));
  vec2 origin = uCenter + uShift;
  vec2 magnified = local * vec2(1.0 / (uMag * h + 1.0));
  vec2 atG = (origin + magnified + refr) * vec2(uUnit);
  vec2 uvG = clamp(vec2(atG.x / uSize.x, atG.y / uSize.y), vec2(0.0005), vec2(0.9995));
  float disp = uDisp * 0.35;
  vec2 atR = (origin + magnified + refr * vec2(disp + 1.0)) * vec2(uUnit);
  vec2 uvR = clamp(vec2(atR.x / uSize.x, atR.y / uSize.y), vec2(0.0005), vec2(0.9995));
  float lod = max(mix(uBlurC, uBlurE, pow(edge, 1.3)) + uBlurShift, 0.0);
  vec4 texelR = backLod(uvR, lod);
  vec4 texelG = backLod(uvG, lod);
  vec2 atB = (origin + magnified + refr * vec2(1.0 - disp)) * vec2(uUnit);
  vec2 uvB = clamp(vec2(atB.x / uSize.x, atB.y / uSize.y), vec2(0.0005), vec2(0.9995));
  vec4 texelB = backLod(uvB, lod);
  vec3 glass = vec3((texelR.xyz + vec3(1.0 - texelR.w) * uSurface).x, (texelG.xyz + vec3(1.0 - texelG.w) * uSurface).y, (texelB.xyz + vec3(1.0 - texelB.w) * uSurface).z);

  // Top reflection
  float nx = local.x / uHalf.x;
  glass = glass * pow(clamp(vec3(1.0) - vec3(1.0, 1.0, 0.72) * vec3(sstep(0.75, -0.05, local.y / uHalf.y) * ((nx * -0.12) + 1.0) * uTopRefl * 0.6 + 0.02), vec3(0.0), vec3(1.0)), vec3(0.45454545454545453));

  // Frosted resting state
  glass = mix(glass, mix(uFrostCenter, uFrostEdge, pow(depth, 1.6)), uFrost);

  // Inner shading
  float up = clamp(-sdfDir.y, 0.0, 1.0);
  float left = clamp(-sdfDir.x, 0.0, 1.0);
  float right = clamp(sdfDir.x, 0.0, 1.0);
  float down = clamp(sdfDir.y, 0.0, 1.0);
  glass = glass * vec3(pow(clamp(1.0 - (sstep(uBevel * -0.19, uBevel * -0.024, dist) * (up + left * 0.6 + right * 0.3 + down * 0.15)) * uInner * 2.2, 0.0, 1.0), 0.45454545454545453));
  glass = glass * vec3(pow(clamp(1.0 - (sstep(uBevel * -0.73, uBevel * -0.13, dist) * left) * uInner * 2.0, 0.0, 1.0), 0.45454545454545453));
  glass = glass * vec3(pow(clamp(1.0 - (exp(-pow((dist + uBevel * 0.45) / (uBevel * 0.26), 2.0)) * (right * 0.9 + up * 0.5 + left * 0.4 + down * 0.3)) * uInner * 1.5, 0.0, 1.0), 0.45454545454545453));

  // Rim light + fresnel (cursor light leans 0.4 at most)
  float lightCos = dot(sdfDir, uLightDir);
  float facing = clamp(lightCos, 0.0, 1.0);
  vec3 rimCol = mix(vec3(1.0, 1.0, 1.0), mix(vec3(0.82, 0.9, 1.08), vec3(1.2, 0.95, 0.78), sstep(0.1, -0.5, nx)), down * 0.6);
  float away = clamp(-lightCos, 0.0, 1.0);
  float lean = uLightMix * 0.4;
  rimCol = mix(rimCol, vec3(0.12, 0.6, 1.2), mix(left, away, lean) * 0.85);
  float rimW = max(uDevicePx * 1.1, 1.0);
  glass = glass + rimCol * vec3(sstep(rimW * 1.6, 0.0, abs(dist + rimW * 1.8)) * mix(pow(right, 2.0) * exp(-pow(local.y / 30.0, 2.0)) * 0.9 + pow(down, 2.0) * 0.2 + pow(left, 2.0) * 0.55, pow(facing, 2.0) * 0.9 + pow(away, 2.0) * 0.55, lean) * uRim + pow(clamp(1.0 - normal.z, 0.0, 1.0), 6.0) * mix(right, facing, lean) * 0.02);

  // Caustic
  glass = glass + vec3(1.0, 0.92, 0.86) * vec3(sstep(0.72, 0.98, depth) * down * uCaustic);

  // Pointer light (LIGHT): white laid over the glass, strongest under the pointer
  glass = mix(glass, vec3(1.0, 1.0, 1.0), uLight.w * max(1.0 - length((p - uCenter) - uLight.xy) / max(uLight.z, 0.001), 0.0));

  // The edge of the lens, one pixel soft (fwidth(dist) ~ 1.25 device px)
  float aa = max(1.25 * uDevicePx, 0.0001);
  float mask = sstep(aa, -aa, dist) * uLensOn;

  // Foreground layer on top (optionally hidden inside the clear lens)
  vec4 fgTexel = uFront.eval(px);
  vec4 fg = fgTexel * vec4(1.0 - (mask * (1.0 - uFrost)) * uFgHide);

  // Glass drop shadow (tight + ambient), kept close to the glass and faded at the canvas border
  vec2 qNear = abs(local - vec2(0.0, uShOff)) - uHalf + vec2(uRadius);
  vec2 qFar = abs(local - vec2(0.0, uShOff * 1.6)) - uHalf + vec2(uRadius);
  float keep = pow(clamp(1.0 - (clamp(((1.0 - sstep(-6.0, uShSoft, (length(max(qNear, 0.0)) + min(max(qNear.x, qNear.y), 0.0)) - uRadius)) * uShOp + (1.0 - sstep(-10.0, uShSoft * 1.5, (length(max(qFar, 0.0)) + min(max(qFar.x, qFar.y), 0.0)) - uRadius)) * uShOp) * (sstep(-0.1, 0.9, local.y / uHalf.y) * 0.92 + 0.08) * sstep(-4.0, 14.0, dist), 0.0, 0.85) * sstep(0.0, 14.0, min(min(px.x, px.y), min(uSize.x - px.x, uSize.y - px.y))) * uLensOn), 0.0, 1.0), 0.45454545454545453);

  // Outside the lens the backdrop under its shadow, inside it the glass, and the foreground over both
  vec4 col = fg + mix(vec4(base.xyz * vec3(keep), base.w + (1.0 - base.w) * (1.0 - keep)), vec4(clamp(glass, vec3(0.0), vec3(1.0)), 1.0), mask) * vec4(1.0 - fg.w);
  return half4(max(col, 0.0));
}
"""
}
