package com.motionscout.motion.gpu

import com.motionscout.motion.MotionConfig

/**
 * GLSL ES 3.10 compute shaders of [GpuChangeDetector] (D-037, D-038). Images are uint arrays with 4 pixels per uint
 * (lowest byte first); the ring holds the blurred frames at slot × (W·H/4).
 *
 * Stays inside what ES 3.1 guarantees on every device: ≤ 128 invocations per workgroup, ≤ 4 storage blocks per shader,
 * bindings 0–3 only (each pass binds its own buffers), shared memory well under 32 KB.
 *
 * Passes: [prep] (blur + gradient + dilation, fused through shared memory), [sample] (statistics per tile),
 * [params] (noise s, tolerance ε per tile), [final] (threshold, pairs, mask and the list of changed pixels).
 */
internal object Shaders {
    /** Output tile of the full-resolution passes: 16 × 8 invocations, each 4 horizontally adjacent pixels. */
    const val TILE_W = 64
    const val TILE_H = 8

    private const val HEAD = """#version 310 es
precision highp float;
precision highp int;
"""

    private const val FRAME = """
uniform int uW;
uniform int uH;
uniform int uCur;
int rf(int i, int n) { return clamp(i < 0 ? -i : (i >= n ? 2 * n - 2 - i : i), 0, n - 1); } // BORDER_REFLECT_101
"""

    private fun f(v: Double) = "%.9e".format(java.util.Locale.ROOT, v)

    /**
     * Blur (3×3 Gaussian, bit-exact 1-2-1/16, reflect-101) → ring; Sobel |gx|/8 + |gy|/8 (round half to even) on the
     * blurred frame (reflect-101); 3×3 dilation (outside ignored) → G. One pass: each stage's halo lives in shared memory.
     * Reflection commutes with the symmetric blur and with |Sobel|, so the halo values equal the reflected ones.
     */
    fun prep() = HEAD + """
#define TW $TILE_W
#define TH $TILE_H
#define RW (TW + 6)
#define RH (TH + 6)
#define BW (TW + 4)
#define BH (TH + 4)
#define GW (TW + 2)
#define GH (TH + 2)
layout(local_size_x = 16, local_size_y = 8) in;
layout(std430, binding = 0) readonly buffer Raw { uint raw[]; };
layout(std430, binding = 1) writeonly buffer Ring { uint ring[]; };
layout(std430, binding = 2) writeonly buffer G8 { uint g8[]; };
$FRAME
shared uint sR[RW * RH];
shared uint sB[BW * BH];
shared uint sG[GW * GH];
uint R(int x, int y) { return sR[y * RW + x]; }
uint B(int x, int y) { return sB[y * BW + x]; }
uint half8(int v) { return uint(min(255.0, roundEven(float(abs(v)) * 0.125))); } // convertScaleAbs(·, 0.125)
void main() {
    int x0 = int(gl_WorkGroupID.x) * TW; int y0 = int(gl_WorkGroupID.y) * TH;
    int l = int(gl_LocalInvocationIndex);
    for (int i = l; i < RW * RH; i += 128) {
        int X = rf(x0 - 3 + i % RW, uW); int Y = rf(y0 - 3 + i / RW, uH);
        uint k = uint(Y * uW + X); sR[i] = (raw[k >> 2] >> ((k & 3u) * 8u)) & 255u;
    }
    barrier();
    for (int i = l; i < BW * BH; i += 128) {
        int x = i % BW + 1; int y = i / BW + 1;
        uint s = R(x - 1, y - 1) + 2u * R(x, y - 1) + R(x + 1, y - 1)
               + 2u * (R(x - 1, y) + 2u * R(x, y) + R(x + 1, y))
               + R(x - 1, y + 1) + 2u * R(x, y + 1) + R(x + 1, y + 1);
        sB[i] = (s + 8u) >> 4;
    }
    barrier();
    for (int i = l; i < GW * GH; i += 128) {
        int x = i % GW + 1; int y = i / GW + 1;
        int sx = int(B(x + 1, y - 1) + 2u * B(x + 1, y) + B(x + 1, y + 1)) - int(B(x - 1, y - 1) + 2u * B(x - 1, y) + B(x - 1, y + 1));
        int sy = int(B(x - 1, y + 1) + 2u * B(x, y + 1) + B(x + 1, y + 1)) - int(B(x - 1, y - 1) + 2u * B(x, y - 1) + B(x + 1, y - 1));
        sG[i] = min(255u, half8(sx) + half8(sy));
    }
    barrier();
    int lx = int(gl_LocalInvocationID.x); int ly = int(gl_LocalInvocationID.y);
    int y = y0 + ly; int xg = x0 + 4 * lx;
    if (y >= uH || xg >= uW) return;
    uint vb = 0u; uint vg = 0u;
    for (int j = 0; j < 4; j++) {
        int x = xg + j; int tx = 4 * lx + j;
        vb |= sB[(ly + 2) * BW + tx + 2] << (uint(j) * 8u);
        uint m = 0u;
        for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
            if (x + dx >= 0 && x + dx < uW && y + dy >= 0 && y + dy < uH) m = max(m, sG[(ly + 1 + dy) * GW + tx + 1 + dx]); // dilate ignores the outside
        }
        vg |= m << (uint(j) * 8u);
    }
    uint o = uint(y * (uW / 4) + xg / 4);
    ring[uint(uCur) * uint(uW * uH / 4) + o] = vb;
    g8[o] = vg;
}
"""

    /** Unfused alternative to [prep], pass 1 of 3: blur raw → ring. Bindings: 0 raw, 1 ring. */
    fun blur() = HEAD + """
layout(local_size_x = 16, local_size_y = 8) in;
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
        uint s = p(x0, y0) + 2u * p(x, y0) + p(x2, y0) + 2u * (p(x0, y) + 2u * p(x, y) + p(x2, y)) + p(x0, y2) + 2u * p(x, y2) + p(x2, y2);
        v |= ((s + 8u) >> 4) << (uint(i) * 8u);
    }
    ring[uint(uCur) * uint(uW * uH / 4) + uint(y * (uW / 4) + gx)] = v;
}
"""

    /** Unfused pass 2 of 3: |Sobel|/8 of the blurred frame → gradient. Bindings: 0 ring, 1 gradient. */
    fun grad() = HEAD + """
layout(local_size_x = 16, local_size_y = 8) in;
layout(std430, binding = 0) readonly buffer Ring { uint ring[]; };
layout(std430, binding = 1) writeonly buffer Grad { uint gr[]; };
$FRAME
uint base;
int p(int x, int y) { uint i = uint(y * uW + x); return int((ring[base + (i >> 2)] >> ((i & 3u) * 8u)) & 255u); }
uint half8(int v) { return uint(min(255.0, roundEven(float(abs(v)) * 0.125))); }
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

    /** Unfused pass 3 of 3: 3×3 dilation of the gradient → G. Bindings: 0 gradient, 1 G. */
    fun dilate() = HEAD + """
layout(local_size_x = 16, local_size_y = 8) in;
layout(std430, binding = 0) readonly buffer Grad { uint gr[]; };
layout(std430, binding = 1) writeonly buffer G8 { uint g8[]; };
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
            if (xx >= 0 && xx < uW && yy >= 0 && yy < uH) m = max(m, p(xx, yy));
        }
        v |= m << (uint(i) * 8u);
    }
    g8[uint(y * (uW / 4) + gx)] = v;
}
"""

    /** The ring: storage buffer at [binding] (buffer warps) or a texture array (texture warps). */
    private fun ringDecl(tex: Boolean, binding: Int) =
        if (tex) "uniform highp usampler2DArray uRing;" else "layout(std430, binding = $binding) readonly buffer Ring { uint ring[]; };"

    /**
     * Warp of frame t−k into frame t (OpenCV warpPerspective, INTER_LINEAR, BORDER_CONSTANT 0) and the valid quad.
     * [tex]: the four bilinear taps come from one textureGather on the ring texture array instead of four buffer loads
     * (D-039); the values and arithmetic are the same.
     */
    private fun warp(nk: Int, tex: Boolean) = """
uniform int uSlot[$nk];
uniform int uActive[$nk];
uniform float uHinv[${9 * nk}];
uniform float uQuad[${8 * nk}];
""" + (if (!tex) """
int px(uint b, int x, int y) {
    if (x < 0 || y < 0 || x >= uW || y >= uH) return 0;
    uint i = uint(y * uW + x); return int((ring[b + (i >> 2)] >> ((i & 3u) * 8u)) & 255u);
}
int cur(int x, int y) { return px(uint(uCur) * uint(uW * uH / 4), x, y); }
""" else """
int cur(int x, int y) { return int(texelFetch(uRing, ivec3(x, y, uCur), 0).r); }
""") + """
int warpAt(int b, int x, int y) {
    int o = 9 * b; float fx = float(x); float fy = float(y);
    float X0 = uHinv[o] * fx + uHinv[o + 1] * fy + uHinv[o + 2];
    float Y0 = uHinv[o + 3] * fx + uHinv[o + 4] * fy + uHinv[o + 5];
    float W = uHinv[o + 6] * fx + uHinv[o + 7] * fy + uHinv[o + 8];
    W = W != 0.0 ? 32.0 / W : 0.0;
    int X = int(roundEven(clamp(X0 * W, -1.0e9, 1.0e9))); int Y = int(roundEven(clamp(Y0 * W, -1.0e9, 1.0e9)));
    int sx = X >> 5; int sy = Y >> 5; int ax = X & 31; int ay = Y & 31;
""" + (if (!tex) """
    uint base = uint(uSlot[b]) * uint(uW * uH / 4);
    int v00 = px(base, sx, sy); int v01 = px(base, sx + 1, sy); int v10 = px(base, sx, sy + 1); int v11 = px(base, sx + 1, sy + 1);
""" else """
    if (sx < -1 || sy < -1 || sx >= uW || sy >= uH) return 0; // all four taps outside the frame
    // One gather of the 2×2 texels around the corner (sx+1, sy+1). Order (GLSL spec): x = (i0, j1), y = (i1, j1),
    // z = (i1, j0), w = (i0, j0). The texture clamps at its edges, so taps outside the frame are zeroed here
    // (BORDER_CONSTANT 0; ES 3.1 has no border-colour mode).
    uvec4 q = textureGather(uRing, vec3((float(sx) + 1.0) / float(uW), (float(sy) + 1.0) / float(uH), float(uSlot[b])), 0);
    bool inX0 = sx >= 0; bool inX1 = sx + 1 < uW; bool inY0 = sy >= 0; bool inY1 = sy + 1 < uH;
    int v00 = inX0 && inY0 ? int(q.w) : 0; int v01 = inX1 && inY0 ? int(q.z) : 0;
    int v10 = inX0 && inY1 ? int(q.x) : 0; int v11 = inX1 && inY1 ? int(q.y) : 0;
""") + """
    int r = v00 * ((32 - ax) * (32 - ay)) + v01 * (ax * (32 - ay)) + v10 * ((32 - ax) * ay) + v11 * (ax * ay);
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

    /**
     * One workgroup per (tile, baseline): histogram of D, and per G level the count and ΣD² of valid pixels.
     * The histogram is accumulated into the stats buffer, which [params] clears again after use.
     */
    fun sample(nk: Int, tx: Int, ty: Int, tex: Boolean = false) = HEAD + """
#define TX $tx
#define TY $ty
#define T ${tx * ty}
#define STRIDE ${256 + 2 * tx * ty * 256}
layout(local_size_x = 128) in;
${ringDecl(tex, 0)}
layout(std430, binding = 1) readonly buffer G8 { uint g8[]; };
layout(std430, binding = 2) buffer Stat { uint stat[]; };
$FRAME
uniform int uF;
uniform int uSW;
uniform int uSH;
${warp(nk, tex)}
#define LOWD 8
shared uint hist[256];
shared uint cnt[256];
shared uint sd2[256];
// Most D are small (noise), so all threads would hit the same few histogram bins: each thread counts D < LOWD in its
// own slots (no atomics, no contention), summed once at the end.
shared uint lowD[LOWD * 128];
uint g(int x, int y) { uint i = uint(y * uW + x); return (g8[i >> 2] >> ((i & 3u) * 8u)) & 255u; }
void main() {
    uint l = gl_LocalInvocationID.x;
    for (uint j = l; j < 256u; j += 128u) { hist[j] = 0u; cnt[j] = 0u; sd2[j] = 0u; }
    for (uint j = 0u; j < uint(LOWD); j++) lowD[j * 128u + l] = 0u;
    barrier();
    int tx = int(gl_WorkGroupID.x); int ty = int(gl_WorkGroupID.y); int b = int(gl_WorkGroupID.z);
    if (uActive[b] != 0) {
        int x0 = tx * uSW / TX; int x1 = (tx + 1) * uSW / TX; int y0 = ty * uSH / TY; int y1 = (ty + 1) * uSH / TY;
        int tw = x1 - x0; int n = tw * (y1 - y0);
        for (int i = int(l); i < n; i += 128) {
            int x = (x0 + i % tw) * uF; int y = (y0 + i / tw) * uF; // INTER_NEAREST sample
            if (!inQuad(b, x, y)) continue;
            uint d = uint(abs(cur(x, y) - warpAt(b, x, y))); uint gg = g(x, y);
            if (d < uint(LOWD)) lowD[d * 128u + l] += 1u; else atomicAdd(hist[d], 1u);
            atomicAdd(cnt[gg], 1u); atomicAdd(sd2[gg], d * d);
        }
    }
    barrier();
    if (l < uint(LOWD)) { uint c = 0u; for (uint j = 0u; j < 128u; j++) c += lowD[l * 128u + j]; hist[l] = c; }
    barrier();
    uint base = uint(b * STRIDE); uint t = uint(ty * TX + tx);
    for (uint j = l; j < 256u; j += 128u) {
        if (hist[j] != 0u) atomicAdd(stat[base + j], hist[j]);
        stat[base + 256u + t * 256u + j] = cnt[j];
        stat[base + 256u + uint(T * 256) + t * 256u + j] = sd2[j];
    }
}
"""

    /**
     * Par buffer layout (std430): float par[NK·(1+T)] (per baseline s, then ε × 16 per tile), uint count, uint list[].
     * [final] appends the index of each changed pixel to the list.
     */
    private fun parBlock(nk: Int, tiles: Int, binding: Int) =
        "layout(std430, binding = $binding) buffer Par { float par[${nk * (1 + tiles)}]; uint count; uint list[]; };"

    /** One workgroup per baseline: s from the histogram median, then ε per tile; clears the histogram and the list. */
    fun params(cfg: MotionConfig, nk: Int, tx: Int, ty: Int) = HEAD + """
#define T ${tx * ty}
#define STRIDE ${256 + 2 * tx * ty * 256}
layout(local_size_x = 64) in;
layout(std430, binding = 0) buffer Stat { uint stat[]; };
${parBlock(nk, tx * ty, 1)}
shared float sS;
void main() {
    int b = int(gl_WorkGroupID.x); uint base = uint(b * STRIDE);
    uint l = gl_LocalInvocationID.x;
    if (l == 0u) {
        uint tot = 0u;
        for (int i = 0; i < 256; i++) tot += stat[base + uint(i)];
        float halfTot = 0.5 * float(tot); uint c = 0u; int med = 255;
        for (int i = 0; i < 256; i++) { c += stat[base + uint(i)]; if (float(c) >= halfTot) { med = i; break; } }
        sS = max(1.0, float(med) / 0.6745);
        par[b * (1 + T)] = sS;
        if (b == 0) count = 0u;
    }
    barrier();
    for (uint j = l; j < 256u; j += 64u) stat[base + j] = 0u; // ready for the next frame
    int t = int(l);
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

    /**
     * Per pixel: changed against a baseline when inside its valid quad and D > K·s + ε·G; changed when changed against
     * both baselines of a pair; border cleared. Writes the mask and appends changed pixels to the list (up to uCap).
     * Lazy: a pair's second baseline is only tested if the first said yes, and the cheap noise-only bound D ≤ round(K·s − ½)
     * is tested before interpolating ε (ε·G ≥ 0, so it can only raise the threshold).
     */
    fun final(cfg: MotionConfig, nk: Int, tx: Int, ty: Int, ks: List<Int>, tex: Boolean = false): String {
        val pairs = cfg.changePairs.joinToString(" || ") { (a, b) -> "(ch(${ks.indexOf(a)}, x, y) && ch(${ks.indexOf(b)}, x, y))" }.ifEmpty { "false" }
        return HEAD + """
#define TX $tx
#define TY $ty
#define T ${tx * ty}
#define NK $nk
layout(local_size_x = 16, local_size_y = 8) in;
${ringDecl(tex, 0)}
layout(std430, binding = 1) readonly buffer G8 { uint g8[]; };
${parBlock(nk, tx * ty, 2)}
layout(std430, binding = 3) writeonly buffer Mask { uint outMask[]; };
$FRAME
uniform int uBorder;
uniform int uCap;
${warp(nk, tex)}
shared float sPar[NK * (1 + T)];
shared int sBase[NK];
uint g(int x, int y) { uint i = uint(y * uW + x); return (g8[i >> 2] >> ((i & 3u) * 8u)) & 255u; }
// cv::resize INTER_LINEAR of the TX×TY ε grid (× 16) to W×H, then convertTo(CV_8U).
int epsAt(int b, int x, int y) {
    float fx = (float(x) + 0.5) * float(TX) / float(uW) - 0.5; float fy = (float(y) + 0.5) * float(TY) / float(uH) - 0.5;
    int sx = int(floor(fx)); float ax = fx - float(sx); int sy = int(floor(fy)); float ay = fy - float(sy);
    if (sx < 0) { sx = 0; ax = 0.0; } if (sx >= TX - 1) { sx = TX - 1; ax = 0.0; }
    if (sy < 0) { sy = 0; ay = 0.0; } if (sy >= TY - 1) { sy = TY - 1; ay = 0.0; }
    int sx1 = min(sx + 1, TX - 1); int sy1 = min(sy + 1, TY - 1); int o = b * (1 + T) + 1;
    float v = (1.0 - ay) * ((1.0 - ax) * sPar[o + sy * TX + sx] + ax * sPar[o + sy * TX + sx1])
            + ay * ((1.0 - ax) * sPar[o + sy1 * TX + sx] + ax * sPar[o + sy1 * TX + sx1]);
    return int(clamp(roundEven(v), 0.0, 255.0));
}
int memo[NK]; // per pixel: 0 not tested, 1 unchanged, 2 changed
int cv; int gg;
bool ch(int b, int x, int y) {
    if (memo[b] == 0) {
        bool c = false;
        if (uActive[b] != 0 && inQuad(b, x, y)) {
            int d = abs(cv - warpAt(b, x, y));
            if (d > sBase[b]) {
                int t1 = int(min(255.0, roundEven(float(gg) * float(epsAt(b, x, y)) * 0.0625)));
                c = d > min(255, t1 + sBase[b]);
            }
        }
        memo[b] = c ? 2 : 1;
    }
    return memo[b] == 2;
}
void main() {
    int l = int(gl_LocalInvocationIndex);
    for (int i = l; i < NK * (1 + T); i += 128) sPar[i] = par[i];
    if (l < NK) sBase[l] = int(roundEven(${f(cfg.changeNoiseK)} * par[l * (1 + T)] - 0.5)); // K·s − ½, rounded as cv::add does
    barrier();
    int gx = int(gl_GlobalInvocationID.x); int y = int(gl_GlobalInvocationID.y);
    if (gx * 4 >= uW || y >= uH) return;
    uint v = 0u;
    for (int i = 0; i < 4; i++) {
        int x = gx * 4 + i;
        if (x < uBorder || y < uBorder || x >= uW - uBorder || y >= uH - uBorder) continue;
        for (int b = 0; b < NK; b++) memo[b] = 0;
        cv = cur(x, y); gg = int(g(x, y));
        if ($pairs) {
            v |= 255u << (uint(i) * 8u);
            uint at = atomicAdd(count, 1u);
            if (at < uint(uCap)) list[at] = uint(y * uW + x);
        }
    }
    outMask[uint(y * (uW / 4) + gx)] = v;
}
"""
    }
}
