package com.motionscout.motion.gpu

import com.motionscout.motion.MotionConfig

/**
 * GLSL ES 3.10 compute shaders of [GpuChangeDetector]. Images are uint arrays with 4 pixels per uint (little end
 * first), frames of the ring at slot × (W·H/4). Bindings: 0 raw upload, 1 ring of blurred frames, 2 gradient,
 * 3 dilated gradient G, 4 statistics, 5 parameters (s, ε per tile × 16), 6 mask.
 * Each full-resolution invocation handles 4 horizontally adjacent pixels (one uint).
 */
internal object Shaders {
    private const val HEAD = """#version 310 es
precision highp float;
precision highp int;
"""

    private const val FRAME = """
uniform int uW;
uniform int uH;
uniform int uCur;
int rf(int i, int n) { return i < 0 ? -i : (i >= n ? 2 * n - 2 - i : i); } // BORDER_REFLECT_101
"""

    private fun f(v: Double) = "%.9e".format(java.util.Locale.ROOT, v)

    fun blur() = HEAD + """
layout(local_size_x = 16, local_size_y = 16) in;
layout(std430, binding = 0) readonly buffer Raw { uint raw[]; };
layout(std430, binding = 1) writeonly buffer Ring { uint ring[]; };
$FRAME
uint p(int x, int y) { uint i = uint(y * uW + x); return (raw[i >> 2] >> ((i & 3u) * 8u)) & 255u; }
void main() {
    int gx = int(gl_GlobalInvocationID.x); int y = int(gl_GlobalInvocationID.y);
    if (gx * 4 >= uW || y >= uH) return;
    int y0 = rf(y - 1, uH); int y2 = rf(y + 1, uH);
    uint v = 0u;
    for (int i = 0; i < 4; i++) {
        int x = gx * 4 + i; int x0 = rf(x - 1, uW); int x2 = rf(x + 1, uW);
        uint s = p(x0, y0) + 2u * p(x, y0) + p(x2, y0)
               + 2u * (p(x0, y) + 2u * p(x, y) + p(x2, y))
               + p(x0, y2) + 2u * p(x, y2) + p(x2, y2);
        v |= ((s + 8u) >> 4) << (uint(i) * 8u);
    }
    ring[uint(uCur) * uint(uW * uH / 4) + uint(y * (uW / 4) + gx)] = v;
}
"""

    fun grad() = HEAD + """
layout(local_size_x = 16, local_size_y = 16) in;
layout(std430, binding = 1) readonly buffer Ring { uint ring[]; };
layout(std430, binding = 2) writeonly buffer Grad { uint gr[]; };
$FRAME
uint base;
int p(int x, int y) { uint i = uint(y * uW + x); return int((ring[base + (i >> 2)] >> ((i & 3u) * 8u)) & 255u); }
uint half8(int v) { return uint(min(255.0, roundEven(float(abs(v)) * 0.125))); } // convertScaleAbs(·, 0.125)
void main() {
    int gx = int(gl_GlobalInvocationID.x); int y = int(gl_GlobalInvocationID.y);
    if (gx * 4 >= uW || y >= uH) return;
    base = uint(uCur) * uint(uW * uH / 4);
    int y0 = rf(y - 1, uH); int y2 = rf(y + 1, uH);
    uint v = 0u;
    for (int i = 0; i < 4; i++) {
        int x = gx * 4 + i; int x0 = rf(x - 1, uW); int x2 = rf(x + 1, uW);
        int sx = (p(x2, y0) + 2 * p(x2, y) + p(x2, y2)) - (p(x0, y0) + 2 * p(x0, y) + p(x0, y2));
        int sy = (p(x0, y2) + 2 * p(x, y2) + p(x2, y2)) - (p(x0, y0) + 2 * p(x, y0) + p(x2, y0));
        v |= min(255u, half8(sx) + half8(sy)) << (uint(i) * 8u);
    }
    gr[uint(y * (uW / 4) + gx)] = v;
}
"""

    fun dilate() = HEAD + """
layout(local_size_x = 16, local_size_y = 16) in;
layout(std430, binding = 2) readonly buffer Grad { uint gr[]; };
layout(std430, binding = 3) writeonly buffer G8 { uint g8[]; };
uniform int uW;
uniform int uH;
uint p(int x, int y) { uint i = uint(y * uW + x); return (gr[i >> 2] >> ((i & 3u) * 8u)) & 255u; }
void main() {
    int gx = int(gl_GlobalInvocationID.x); int y = int(gl_GlobalInvocationID.y);
    if (gx * 4 >= uW || y >= uH) return;
    uint v = 0u;
    for (int i = 0; i < 4; i++) {
        int x = gx * 4 + i; uint m = 0u;
        for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
            int xx = x + dx; int yy = y + dy;
            if (xx >= 0 && xx < uW && yy >= 0 && yy < uH) m = max(m, p(xx, yy)); // dilate ignores the outside
        }
        v |= m << (uint(i) * 8u);
    }
    g8[uint(y * (uW / 4) + gx)] = v;
}
"""

    /** Warp of frame t−k into frame t (OpenCV warpPerspective, INTER_LINEAR, BORDER_CONSTANT 0) and the valid quad. */
    private fun warp(nk: Int) = """
uniform int uSlot[$nk];
uniform int uActive[$nk];
uniform float uHinv[${9 * nk}];
uniform float uQuad[${8 * nk}];
int px(uint b, int x, int y) {
    if (x < 0 || y < 0 || x >= uW || y >= uH) return 0;
    uint i = uint(y * uW + x); return int((ring[b + (i >> 2)] >> ((i & 3u) * 8u)) & 255u);
}
int cur(int x, int y) { return px(uint(uCur) * uint(uW * uH / 4), x, y); }
int warpAt(int b, int x, int y) {
    int o = 9 * b; float fx = float(x); float fy = float(y);
    float X0 = uHinv[o] * fx + uHinv[o + 1] * fy + uHinv[o + 2];
    float Y0 = uHinv[o + 3] * fx + uHinv[o + 4] * fy + uHinv[o + 5];
    float W = uHinv[o + 6] * fx + uHinv[o + 7] * fy + uHinv[o + 8];
    W = W != 0.0 ? 32.0 / W : 0.0;
    int X = int(roundEven(clamp(X0 * W, -1.0e9, 1.0e9))); int Y = int(roundEven(clamp(Y0 * W, -1.0e9, 1.0e9)));
    int sx = X >> 5; int sy = Y >> 5; int ax = X & 31; int ay = Y & 31;
    uint base = uint(uSlot[b]) * uint(uW * uH / 4);
    int r = px(base, sx, sy) * ((32 - ax) * (32 - ay)) + px(base, sx + 1, sy) * (ax * (32 - ay))
          + px(base, sx, sy + 1) * ((32 - ax) * ay) + px(base, sx + 1, sy + 1) * (ax * ay);
    return clamp((r * 32 + 16384) >> 15, 0, 255); // weights × 32 = OpenCV's 15-bit fixed point, exact here
}
bool inQuad(int b, int x, int y) {
    int o = 8 * b; float qx = float(x); float qy = float(y); bool pos = true; bool neg = true;
    for (int i = 0; i < 4; i++) {
        int j = (i + 1) & 3;
        float ax = uQuad[o + 2 * i]; float ay = uQuad[o + 2 * i + 1]; float bx = uQuad[o + 2 * j]; float by = uQuad[o + 2 * j + 1];
        float c = (bx - ax) * (qy - ay) - (by - ay) * (qx - ax);
        if (c < 0.0) pos = false;
        if (c > 0.0) neg = false;
    }
    return pos || neg;
}
"""

    /** One workgroup per (tile, baseline): histogram of D, and per G level the count and ΣD² of valid pixels. */
    fun sample(nk: Int, tx: Int, ty: Int) = HEAD + """
#define TX $tx
#define TY $ty
#define T ${tx * ty}
#define STRIDE ${256 + 2 * tx * ty * 256}
layout(local_size_x = 256) in;
layout(std430, binding = 1) readonly buffer Ring { uint ring[]; };
layout(std430, binding = 3) readonly buffer G8 { uint g8[]; };
layout(std430, binding = 4) buffer Stat { uint stat[]; };
$FRAME
uniform int uF;
uniform int uSW;
uniform int uSH;
${warp(nk)}
shared uint hist[256];
shared uint cnt[256];
shared uint sd2[256];
uint g(int x, int y) { uint i = uint(y * uW + x); return (g8[i >> 2] >> ((i & 3u) * 8u)) & 255u; }
void main() {
    uint l = gl_LocalInvocationID.x;
    hist[l] = 0u; cnt[l] = 0u; sd2[l] = 0u;
    barrier();
    int tx = int(gl_WorkGroupID.x); int ty = int(gl_WorkGroupID.y); int b = int(gl_WorkGroupID.z);
    if (uActive[b] != 0) {
        int x0 = tx * uSW / TX; int x1 = (tx + 1) * uSW / TX; int y0 = ty * uSH / TY; int y1 = (ty + 1) * uSH / TY;
        int tw = x1 - x0; int n = tw * (y1 - y0);
        for (int i = int(l); i < n; i += 256) {
            int x = (x0 + i % tw) * uF; int y = (y0 + i / tw) * uF; // INTER_NEAREST sample
            if (!inQuad(b, x, y)) continue;
            uint d = uint(abs(cur(x, y) - warpAt(b, x, y))); uint gg = g(x, y);
            atomicAdd(hist[d], 1u); atomicAdd(cnt[gg], 1u); atomicAdd(sd2[gg], d * d);
        }
    }
    barrier();
    uint base = uint(b * STRIDE); uint t = uint(ty * TX + tx);
    if (hist[l] != 0u) atomicAdd(stat[base + l], hist[l]);
    stat[base + 256u + t * 256u + l] = cnt[l];
    stat[base + 256u + uint(T * 256) + t * 256u + l] = sd2[l];
}
"""

    /** One workgroup per baseline: s from the histogram median, then ε per tile (stored × 16). */
    fun params(cfg: MotionConfig, tx: Int, ty: Int) = HEAD + """
#define T ${tx * ty}
#define STRIDE ${256 + 2 * tx * ty * 256}
layout(local_size_x = 64) in;
layout(std430, binding = 4) readonly buffer Stat { uint stat[]; };
layout(std430, binding = 5) writeonly buffer Par { float par[]; };
shared float sS;
void main() {
    int b = int(gl_WorkGroupID.x); uint base = uint(b * STRIDE);
    if (gl_LocalInvocationID.x == 0u) {
        uint tot = 0u;
        for (int i = 0; i < 256; i++) tot += stat[base + uint(i)];
        float halfTot = 0.5 * float(tot); uint c = 0u; int med = 255;
        for (int i = 0; i < 256; i++) { c += stat[base + uint(i)]; if (float(c) >= halfTot) { med = i; break; } }
        sS = max(1.0, float(med) / 0.6745);
        par[b * (1 + T)] = sS;
    }
    barrier();
    int t = int(gl_LocalInvocationID.x);
    if (t >= T) return;
    float thr = 8.0 * sS; float r2 = 0.0; uint n = 0u;
    uint c0 = base + 256u + uint(t * 256); uint d0 = base + 256u + uint(T * 256) + uint(t * 256);
    for (int g = 1; g < 256; g++) {
        if (float(g) > thr) { n += stat[c0 + uint(g)]; r2 += float(stat[d0 + uint(g)]) / float(g * g); }
    }
    float e = float(n) < ${f(cfg.changeTileMinEdges.toDouble())} ? ${f(cfg.changeEpsMax)}
        : clamp(${f(cfg.changeEpsPerRms)} * sqrt(r2 / float(n)), ${f(cfg.changeEpsMin)}, ${f(cfg.changeEpsMax)});
    par[b * (1 + T) + 1 + t] = e * 16.0;
}
"""

    /** Per pixel: changed against each baseline (D > K·s + ε·G, inside the valid quad), pairs, border → mask. */
    fun final(cfg: MotionConfig, nk: Int, tx: Int, ty: Int, ks: List<Int>): String {
        val pairs = cfg.changePairs.joinToString(" || ") { (a, b) -> "(c[${ks.indexOf(a)}] && c[${ks.indexOf(b)}])" }.ifEmpty { "false" }
        return HEAD + """
#define TX $tx
#define TY $ty
#define T ${tx * ty}
#define NK $nk
layout(local_size_x = 16, local_size_y = 16) in;
layout(std430, binding = 1) readonly buffer Ring { uint ring[]; };
layout(std430, binding = 3) readonly buffer G8 { uint g8[]; };
layout(std430, binding = 5) readonly buffer Par { float par[]; };
layout(std430, binding = 6) writeonly buffer Mask { uint outMask[]; };
$FRAME
uniform int uBorder;
${warp(nk)}
uint g(int x, int y) { uint i = uint(y * uW + x); return (g8[i >> 2] >> ((i & 3u) * 8u)) & 255u; }
float gridAt(int b, int i, int j) { return par[b * (1 + T) + 1 + j * TX + i]; }
// cv::resize INTER_LINEAR of the TX×TY ε grid to W×H, then convertTo(CV_8U).
int epsAt(int b, int x, int y) {
    float fx = (float(x) + 0.5) * float(TX) / float(uW) - 0.5; float fy = (float(y) + 0.5) * float(TY) / float(uH) - 0.5;
    int sx = int(floor(fx)); float ax = fx - float(sx); int sy = int(floor(fy)); float ay = fy - float(sy);
    if (sx < 0) { sx = 0; ax = 0.0; } if (sx >= TX - 1) { sx = TX - 1; ax = 0.0; }
    if (sy < 0) { sy = 0; ay = 0.0; } if (sy >= TY - 1) { sy = TY - 1; ay = 0.0; }
    int sx1 = min(sx + 1, TX - 1); int sy1 = min(sy + 1, TY - 1);
    float v = (1.0 - ay) * ((1.0 - ax) * gridAt(b, sx, sy) + ax * gridAt(b, sx1, sy))
            + ay * ((1.0 - ax) * gridAt(b, sx, sy1) + ax * gridAt(b, sx1, sy1));
    return int(clamp(roundEven(v), 0.0, 255.0));
}
void main() {
    int gx = int(gl_GlobalInvocationID.x); int y = int(gl_GlobalInvocationID.y);
    if (gx * 4 >= uW || y >= uH) return;
    uint v = 0u;
    for (int i = 0; i < 4; i++) {
        int x = gx * 4 + i;
        if (x < uBorder || y < uBorder || x >= uW - uBorder || y >= uH - uBorder) continue;
        bool c[NK];
        int gg = int(g(x, y)); int cv = cur(x, y);
        for (int b = 0; b < NK; b++) {
            c[b] = false;
            if (uActive[b] == 0 || !inQuad(b, x, y)) continue;
            float s = par[b * (1 + T)];
            int t1 = int(min(255.0, roundEven(float(gg) * float(epsAt(b, x, y)) * 0.0625)));
            int thr = min(255, t1 + int(roundEven(${f(cfg.changeNoiseK)} * s - 0.5)));
            c[b] = abs(cv - warpAt(b, x, y)) > thr;
        }
        if ($pairs) v |= 255u << (uint(i) * 8u);
    }
    outMask[uint(y * (uW / 4) + gx)] = v;
}
"""
    }
}
