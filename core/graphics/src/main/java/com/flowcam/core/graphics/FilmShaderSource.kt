package com.flowcam.core.graphics

/**
 * FlowCam 第三阶段统一 GLSL ES 3.00 着色器源码库。
 * 实时取景（External OES）与离屏高分辨率导出（2D Texture）共用完全一致的核心胶片调色函数，
 * 并通过归一化坐标实现跨分辨率一致的胶片颗粒尺度与镜头暗角中心。
 */
object FilmShaderSource {

    const val FULLSCREEN_VERTEX_SHADER: String = """#version 300 es
precision highp float;
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uTexMatrix;
out vec2 vTexCoord;
out vec2 vNormCoord;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vec4 transformed = uTexMatrix * vec4(aTexCoord, 0.0, 1.0);
    vTexCoord = transformed.xy;
    vNormCoord = aTexCoord;
}
"""

    private const val SHARED_FILM_UNIFORMS_AND_FUNCTIONS: String = """
uniform float uIntensity;
uniform float uTemperature;
uniform float uTint;
uniform float uSaturation;
uniform float uContrast;
uniform float uHighlightComp;
uniform float uShadowLift;
uniform float uBlacks;
uniform float uFade;
uniform float uExposure;
uniform float uGrain;
uniform float uVignette;
uniform float uBloom;
uniform float uSoftFocus;
uniform vec3 uSplitShadow;
uniform vec3 uSplitHighlight;
uniform float uAspectRatio;
uniform int uQualityTier;
uniform float uHasLut;
uniform float uLutStrength;
uniform float uLutSize;
uniform highp sampler3D uLutTexture;
uniform vec2 uTexelSize;

const vec3 LUMA_WEIGHTS = vec3(0.2126, 0.7152, 0.0722);

float filmHash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

// 近似高斯分布的细腻胶片银盐颗粒（不随帧闪烁，且按归一化参考分辨率缩放）
float filmGrainNoise(vec2 normUv, float aspect) {
    vec2 grainUv = floor(normUv * vec2(720.0 * aspect, 720.0));
    float n1 = filmHash(grainUv);
    float n2 = filmHash(grainUv + vec2(17.13, 31.71));
    return (n1 + n2) - 1.0;
}

vec3 applyLut3d(vec3 color) {
    float scale = (uLutSize - 1.0) / max(uLutSize, 2.0);
    float offset = 0.5 / max(uLutSize, 2.0);
    vec3 coord = clamp(color, 0.0, 1.0) * scale + offset;
    return texture(uLutTexture, coord).rgb;
}

vec3 applyToneAndColor(vec3 orig, vec3 softSample, vec3 brightGlow, vec2 normUv) {
    if (uIntensity <= 0.0001) {
        return orig;
    }

    vec3 c = orig;

    // 1. 柔光与高光泛光（低功耗档跳过采样叠加）
    if (uQualityTier >= 1) {
        if (uSoftFocus > 0.001) {
            c = mix(c, softSample, uSoftFocus * 0.34);
        }
        if (uBloom > 0.001) {
            c = clamp(c + brightGlow * (uBloom * 0.48), 0.0, 1.0);
        }
    }

    // 2. 曝光微调
    if (abs(uExposure) > 0.0001) {
        c = clamp(c * exp2(uExposure * 0.85), 0.0, 1.0);
    }

    // 3. 感知白平衡（色温 + 色调），保持高光不过度发黄
    float lum0 = dot(c, LUMA_WEIGHTS);
    float highlightProtect = 1.0 - smoothstep(0.72, 1.0, lum0) * 0.35;
    vec3 wbShift = vec3(
        uTemperature * 0.165 + uTint * 0.055,
        -uTint * 0.105 + uTemperature * 0.018,
        -uTemperature * 0.185 + uTint * 0.055
    ) * highlightProtect;
    c = clamp(c + wbShift, 0.0, 1.0);

    // 4. 非线性影调曲线（高光肩部压缩 + 阴影层次抬升 + 黑位 + 褪色 + S曲线对比度）
    float lum = dot(c, LUMA_WEIGHTS);
    if (uHighlightComp > 0.001) {
        // 柔和肩部压缩，保护天空与云层细节不产生断层
        float k = uHighlightComp * 1.35;
        vec3 shoulder = c / (1.0 + k * max(c - 0.55, 0.0));
        float hiWeight = smoothstep(0.45, 0.96, lum);
        c = mix(c, shoulder, hiWeight * 0.88);
    }

    if (uShadowLift > 0.001) {
        float shWeight = pow(1.0 - clamp(lum, 0.0, 1.0), 2.15);
        c = clamp(c + vec3(uShadowLift * 0.19 * shWeight), 0.0, 1.0);
    }

    if (abs(uBlacks) > 0.001) {
        float blkWeight = pow(1.0 - clamp(lum, 0.0, 1.0), 3.0);
        c = clamp(c + vec3(uBlacks * 0.12 * blkWeight), 0.0, 1.0);
    }

    // S 曲线对比度（低功耗档使用轻量线性近似）
    if (abs(uContrast) > 0.001) {
        if (uQualityTier == 0) {
            c = clamp((c - 0.5) * (1.0 + uContrast * 0.55) + 0.5, 0.0, 1.0);
        } else {
            vec3 sCurve = c * c * (3.0 - 2.0 * c);
            if (uContrast >= 0.0) {
                c = mix(c, sCurve, clamp(uContrast * 0.85, 0.0, 0.95));
            } else {
                c = mix(c, (c - 0.5) * 0.65 + 0.5, clamp(-uContrast * 0.85, 0.0, 0.9));
            }
        }
    }

    // 5. 分离色调（暗部/亮部微妙色彩层次）
    float lumAfter = dot(c, LUMA_WEIGHTS);
    float shadowMask = 1.0 - smoothstep(0.08, 0.58, lumAfter);
    float highlightMask = smoothstep(0.42, 0.92, lumAfter);
    c = clamp(c + uSplitShadow * shadowMask + uSplitHighlight * highlightMask, 0.0, 1.0);

    // 6. 饱和度（带轻度肤色与高饱和保护，避免廉价过饱和）
    float gray = dot(c, LUMA_WEIGHTS);
    float satFactor = clamp(1.0 + uSaturation, 0.0, 2.2);
    if (satFactor > 1.0) {
        float maxCh = max(c.r, max(c.g, c.b));
        float minCh = min(c.r, min(c.g, c.b));
        float currentSat = maxCh - minCh;
        float skinMask = smoothstep(0.05, 0.25, c.r - c.b) * smoothstep(0.0, 0.18, c.r - c.g) * (1.0 - smoothstep(0.45, 0.85, currentSat));
        float adaptiveBoost = mix(satFactor, 1.0 + (satFactor - 1.0) * 0.58, skinMask);
        c = mix(vec3(gray), c, adaptiveBoost);
    } else {
        c = mix(vec3(gray), c, satFactor);
    }
    c = clamp(c, 0.0, 1.0);

    // 7. 胶片褪色（相纸哑光黑位）
    if (uFade > 0.001) {
        float floorVal = uFade * 0.115;
        c = c * (1.0 - floorVal * 0.65) + floorVal;
    }

    // 8. 可选 3D LUT 融合通道
    if (uHasLut > 0.5 && uLutStrength > 0.001) {
        vec3 lutColor = applyLut3d(c);
        c = mix(c, lutColor, clamp(uLutStrength, 0.0, 1.0));
    }

    // 9. 归一化细腻胶片颗粒（中灰段最明显，高光/暗部衰减，不随分辨率异常放大）
    if (uGrain > 0.001) {
        float tierGrain = (uQualityTier == 0) ? 0.45 : ((uQualityTier == 1) ? 0.85 : 1.0);
        float noise = filmGrainNoise(normUv, max(uAspectRatio, 0.4));
        float midMask = 1.0 - abs(dot(c, LUMA_WEIGHTS) * 2.0 - 1.0);
        float grainAmp = uGrain * tierGrain * 0.068 * (0.45 + 0.55 * midMask);
        c = clamp(c + vec3(noise * grainAmp), 0.0, 1.0);
    }

    // 10. 居中光学镜头暗角（保持纵横比对称）
    if (uVignette > 0.001) {
        vec2 centered = (normUv - 0.5) * vec2(max(uAspectRatio, 1.0), max(1.0 / max(uAspectRatio, 0.2), 1.0));
        float dist = length(centered);
        float vig = smoothstep(0.32, 0.88, dist);
        c *= (1.0 - vig * uVignette * 0.42);
    }

    return clamp(mix(orig, c, clamp(uIntensity, 0.0, 1.0)), 0.0, 1.0);
}
"""

    private fun buildFilmFragmentShader(isExternalOes: Boolean): String {
        val header = if (isExternalOes) {
            """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTexture;
"""
        } else {
            """#version 300 es
precision highp float;
uniform sampler2D uTexture;
"""
        }

        return """$header
in vec2 vTexCoord;
in vec2 vNormCoord;
out vec4 fragColor;

$SHARED_FILM_UNIFORMS_AND_FUNCTIONS

void sampleSoftAndBloom(vec2 uv, out vec3 softCol, out vec3 glowCol) {
    vec3 center = texture(uTexture, uv).rgb;
    if (uQualityTier == 0 || (uBloom <= 0.001 && uSoftFocus <= 0.001)) {
        softCol = center;
        glowCol = vec3(0.0);
        return;
    }
    vec2 step1 = uTexelSize * 2.2;
    vec3 s0 = texture(uTexture, clamp(uv + vec2(step1.x, 0.0), 0.0, 1.0)).rgb;
    vec3 s1 = texture(uTexture, clamp(uv - vec2(step1.x, 0.0), 0.0, 1.0)).rgb;
    vec3 s2 = texture(uTexture, clamp(uv + vec2(0.0, step1.y), 0.0, 1.0)).rgb;
    vec3 s3 = texture(uTexture, clamp(uv - vec2(0.0, step1.y), 0.0, 1.0)).rgb;
    vec3 sum = center * 0.28 + (s0 + s1 + s2 + s3) * 0.18;

    vec3 glow = max(center - 0.72, 0.0) * 0.24
        + (max(s0 - 0.72, 0.0) + max(s1 - 0.72, 0.0) + max(s2 - 0.72, 0.0) + max(s3 - 0.72, 0.0)) * 0.19;

    if (uQualityTier >= 2) {
        vec2 step2 = uTexelSize * 4.5;
        vec3 d0 = texture(uTexture, clamp(uv + vec2(step2.x, step2.y), 0.0, 1.0)).rgb;
        vec3 d1 = texture(uTexture, clamp(uv + vec2(-step2.x, step2.y), 0.0, 1.0)).rgb;
        vec3 d2 = texture(uTexture, clamp(uv + vec2(step2.x, -step2.y), 0.0, 1.0)).rgb;
        vec3 d3 = texture(uTexture, clamp(uv + vec2(-step2.x, -step2.y), 0.0, 1.0)).rgb;
        sum = sum * 0.68 + (d0 + d1 + d2 + d3) * 0.08;
        glow = glow * 0.65 + (max(d0 - 0.70, 0.0) + max(d1 - 0.70, 0.0) + max(d2 - 0.70, 0.0) + max(d3 - 0.70, 0.0)) * 0.14;
    }

    softCol = sum;
    glowCol = glow;
}

void main() {
    vec4 src = texture(uTexture, vTexCoord);
    vec3 softCol;
    vec3 glowCol;
    sampleSoftAndBloom(vTexCoord, softCol, glowCol);
    vec3 graded = applyToneAndColor(src.rgb, softCol, glowCol, vNormCoord);
    fragColor = vec4(graded, src.a);
}
"""
    }

    val LIVE_OES_FRAGMENT_SHADER: String = buildFilmFragmentShader(isExternalOes = true)
    val OFFLINE_2D_FRAGMENT_SHADER: String = buildFilmFragmentShader(isExternalOes = false)

    /** 2-Pass 分离式高斯模糊片元着色器（用于 GPU 动态背景 FBO 降采样模糊） */
    const val SEPARABLE_BLUR_FRAGMENT_SHADER: String = """#version 300 es
precision highp float;
uniform sampler2D uTexture;
uniform vec2 uDirection;
uniform float uRadius;
in vec2 vTexCoord;
out vec4 fragColor;

void main() {
    float weights[5] = float[](0.227027, 0.1945946, 0.1216216, 0.054054, 0.016216);
    vec3 acc = texture(uTexture, vTexCoord).rgb * weights[0];
    for (int i = 1; i < 5; i++) {
        vec2 offset = uDirection * (float(i) * uRadius);
        acc += texture(uTexture, clamp(vTexCoord + offset, 0.002, 0.998)).rgb * weights[i];
        acc += texture(uTexture, clamp(vTexCoord - offset, 0.002, 0.998)).rgb * weights[i];
    }
    fragColor = vec4(acc, 1.0);
}
"""

    /** 动态背景合成输出着色器（含平滑亮度压暗渐变，确保玻璃按钮与白色文字可读性） */
    const val BACKGROUND_BLIT_FRAGMENT_SHADER: String = """#version 300 es
precision highp float;
uniform sampler2D uTexture;
uniform float uDimAmount;
in vec2 vTexCoord;
in vec2 vNormCoord;
out vec4 fragColor;

void main() {
    vec3 col = texture(uTexture, vTexCoord).rgb;
    float verticalShade = mix(0.76, 1.18, smoothstep(0.0, 1.0, 1.0 - vNormCoord.y));
    float dim = clamp(uDimAmount * verticalShade, 0.12, 0.72);
    vec3 tinted = mix(col, vec3(0.03, 0.06, 0.12), dim * 0.35);
    fragColor = vec4(tinted * (1.0 - dim), 1.0);
}
"""
}
