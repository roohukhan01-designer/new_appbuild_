package com.roohu.clipforge;

import android.content.Context;
import android.opengl.GLES20;

import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.GlProgram;
import androidx.media3.common.util.GlUtil;
import androidx.media3.common.util.Size;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.BaseGlShaderProgram;
import androidx.media3.effect.GlEffect;
import androidx.media3.effect.GlShaderProgram;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Cinematic GPU look in one pass: radial chromatic aberration, glitch slices, soft bloom on highlights,
 * teal/orange grade, vignette and film grain. Aberration, glitch and bloom kick on every punch moment.
 */
@UnstableApi
final class FxEffect implements GlEffect {
    static final int STYLES = 7;   // 0 chroma+glitch, 1 shake, 2 zoom-in, 3 whip blur, 4 flash, 5 rgb split, 6 colour pop
    private static int lastStyle = -1;
    private final double[] punches;
    private final int[] styles;

    FxEffect(double[] punches) {
        this.punches = punches.clone();
        Arrays.sort(this.punches);
        this.styles = styleSequence(this.punches.length);
    }

    /** One style per punch, shuffled so that a style does not come back until all others were used (also not right after the previous clip's last one). */
    private static synchronized int[] styleSequence(int n) {
        int[] out = new int[n];
        List<Integer> bag = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (bag.isEmpty()) {
                for (int k = 0; k < STYLES; k++) bag.add(k);
                Collections.shuffle(bag);
                if (lastStyle >= 0 && bag.get(0) == lastStyle && bag.size() > 1) Collections.swap(bag, 0, bag.size() - 1);
            }
            out[i] = bag.remove(0);
            lastStyle = out[i];
        }
        return out;
    }

    @Override
    public GlShaderProgram toGlShaderProgram(Context context, boolean useHdr) throws VideoFrameProcessingException {
        return new Program(useHdr, punches, styles);
    }

    private static final String VERT =
            "attribute vec4 aFramePosition;\n"
            + "varying vec2 vTexSamplingCoord;\n"
            + "void main() {\n"
            + "  gl_Position = aFramePosition;\n"
            + "  vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;\n"
            + "}\n";

    private static final String FRAG =
            "precision highp float;\n"
            + "uniform sampler2D uTexSampler;\n"
            + "uniform float uTime;\n"
            + "uniform float uPunch;\n"
            + "uniform float uStyle;\n"
            + "uniform vec2 uRes;\n"
            + "varying vec2 vTexSamplingCoord;\n"
            + "float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }\n"
            + "void main() {\n"
            + "  vec2 uv = vTexSamplingCoord;\n"
            + "  float p = uPunch;\n"
            + "  float s = uStyle;\n"
            + "  float st0 = step(s, 0.5);\n"
            + "  float st1 = step(0.5, s) * step(s, 1.5);\n"
            + "  float st2 = step(1.5, s) * step(s, 2.5);\n"
            + "  float st3 = step(2.5, s) * step(s, 3.5);\n"
            + "  float st4 = step(3.5, s) * step(s, 4.5);\n"
            + "  float st5 = step(4.5, s) * step(s, 5.5);\n"
            + "  float st6 = step(5.5, s);\n"
            + "  float tick = floor(uTime * 30.0);\n"
            + "  vec2 c = uv - 0.5;\n"
            + "  vec2 jit = vec2(hash(vec2(tick, 1.0)), hash(vec2(tick, 2.0))) - 0.5;\n"
            + "  uv += jit * 0.04 * p * st1;\n"
            + "  uv = mix(uv, 0.5 + c / (1.0 + 0.18 * p), st2);\n"
            + "  c = uv - 0.5;\n"
            + "  float r2 = dot(c, c);\n"
            + "  float band = floor(uv.y * 24.0);\n"
            + "  float on = step(0.6, hash(vec2(band * 1.7, tick))) * st0;\n"
            + "  uv.x += (hash(vec2(band, tick)) - 0.5) * 0.05 * p * on;\n"
            + "  float ab = 0.0012 + 0.010 * p * (1.0 - st5);\n"
            + "  vec2 dir = normalize(c + vec2(0.00001)) * ab * (0.6 + r2 * 4.0);\n"
            + "  dir = mix(dir, vec2(0.022 * p, 0.0), st5);\n"
            + "  vec3 col;\n"
            + "  col.r = texture2D(uTexSampler, uv + dir).r;\n"
            + "  col.g = texture2D(uTexSampler, uv).g;\n"
            + "  col.b = texture2D(uTexSampler, uv - dir).b;\n"
            + "  if (st3 > 0.5) {\n"
            + "    vec3 wb = vec3(0.0);\n"
            + "    for (int j = 0; j < 8; j++) {\n"
            + "      wb += texture2D(uTexSampler, uv + vec2((float(j) - 3.5) * 0.012 * p, 0.0)).rgb;\n"
            + "    }\n"
            + "    col = mix(col, wb / 8.0, min(1.0, p * 1.1));\n"
            + "  }\n"
            + "  float rk = st0 + 0.5 * st2;\n"
            + "  if (rk > 0.0) {\n"
            + "    vec3 zb = vec3(0.0);\n"
            + "    float zk = 0.05 * p;\n"
            + "    for (int j = 0; j < 6; j++) {\n"
            + "      zb += texture2D(uTexSampler, uv - c * zk * float(j) / 5.0).rgb;\n"
            + "    }\n"
            + "    col = mix(col, zb / 6.0, min(1.0, p * 0.85) * rk);\n"
            + "  }\n"
            + "  vec2 px = 1.0 / uRes;\n"
            + "  vec3 bl = vec3(0.0);\n"
            + "  for (int i = 0; i < 8; i++) {\n"
            + "    float a = float(i) * 0.785398;\n"
            + "    vec2 o = vec2(cos(a), sin(a)) * px * 6.0;\n"
            + "    bl += max(texture2D(uTexSampler, uv + o).rgb - 0.72, 0.0);\n"
            + "  }\n"
            + "  col += bl * (0.16 + 0.25 * p);\n"
            + "  col += vec3(0.55 * p) * st4;\n"
            + "  float g = dot(col, vec3(0.299, 0.587, 0.114));\n"
            + "  col = mix(col, mix(vec3(g), col, 1.0 + 1.3 * p), st6);\n"
            + "  col = mix(col, (col - 0.5) * (1.0 + 0.35 * p) + 0.5, st6);\n"
            + "  float lum = dot(col, vec3(0.299, 0.587, 0.114));\n"
            + "  col = mix(col, col * vec3(1.05, 1.0, 0.95), smoothstep(0.5, 1.0, lum));\n"
            + "  col = mix(col, col * vec3(0.92, 1.0, 1.06), 1.0 - smoothstep(0.0, 0.5, lum));\n"
            + "  col = (col - 0.5) * 1.06 + 0.5;\n"
            + "  col *= 1.0 - 0.38 * smoothstep(0.25, 0.75, r2 * 2.2);\n"
            + "  col += (hash(uv * uRes + vec2(fract(uTime) * 100.0)) - 0.5) * 0.045;\n"
            + "  gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);\n"
            + "}\n";

    private static final class Program extends BaseGlShaderProgram {
        private final GlProgram gl;
        private final double[] pk;
        private final int[] styles;
        private int w = 1, h = 1;

        Program(boolean useHdr, double[] pk, int[] styles) throws VideoFrameProcessingException {
            super(useHdr, 1);
            this.pk = pk;
            this.styles = styles;
            try {
                gl = new GlProgram(VERT, FRAG);
                gl.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(),
                        GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE);
            } catch (GlUtil.GlException e) {
                throw new VideoFrameProcessingException(e);
            }
        }

        @Override public Size configure(int inputWidth, int inputHeight) {
            w = inputWidth; h = inputHeight;
            return new Size(inputWidth, inputHeight);
        }

        @Override public void drawFrame(int inputTexId, long presentationTimeUs) throws VideoFrameProcessingException {
            try {
                double t = presentationTimeUs / 1e6;
                int k = -1;
                for (int i = 0; i < pk.length; i++) { if (pk[i] <= t) k = i; else break; }
                double d = k >= 0 ? t - pk[k] : -1;
                gl.use();
                gl.setSamplerTexIdUniform("uTexSampler", inputTexId, 0);
                gl.setFloatUniform("uTime", (float) t);
                gl.setFloatUniform("uStyle", k >= 0 && k < styles.length ? styles[k] : 0);
                gl.setFloatUniform("uPunch", (float) (d >= 0 && d <= 1.0 ? Math.exp(-d / 0.22) : 0));
                gl.setFloatsUniform("uRes", new float[]{w, h});
                gl.bindAttributesAndUniforms();
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                GlUtil.checkGlError();
            } catch (GlUtil.GlException e) {
                throw new VideoFrameProcessingException(e, presentationTimeUs);
            }
        }

        @Override public void release() throws VideoFrameProcessingException {
            super.release();
            try { gl.delete(); } catch (GlUtil.GlException e) { throw new VideoFrameProcessingException(e); }
        }
    }
}
