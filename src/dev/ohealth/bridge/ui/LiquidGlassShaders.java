/*
 * Ported from Kyant0/AndroidLiquidGlass (https://github.com/Kyant0/AndroidLiquidGlass)
 * Copyright 2025 Kyant
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package dev.ohealth.bridge.ui;

import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.RenderEffect;

/**
 * Kyant0/AndroidLiquidGlass 官方 AGSL 着色器移植集合（Apache-2.0）。
 */
final class LiquidGlassShaders {

    private static final String ROUNDED_RECT_SDF =
            "float radiusAt(float2 centeredCoord, float4 radii) {\n"
            + "    if (centeredCoord.x >= 0.0) {\n"
            + "        if (centeredCoord.y <= 0.0) return radii.y;\n"
            + "        else return radii.z;\n"
            + "    } else {\n"
            + "        if (centeredCoord.y <= 0.0) return radii.x;\n"
            + "        else return radii.w;\n"
            + "    }\n"
            + "}\n"
            + "\n"
            + "float sdRoundedRect(float2 coord, float2 halfSize, float radius) {\n"
            + "    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));\n"
            + "    float outside = length(max(cornerCoord, 0.0)) - radius;\n"
            + "    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);\n"
            + "    return outside + inside;\n"
            + "}\n"
            + "\n"
            + "float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {\n"
            + "    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));\n"
            + "    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {\n"
            + "        float2 mc = max(cornerCoord, 0.0);\n"
            + "        float l = max(length(mc), 0.0001);\n"
            + "        return sign(coord) * (mc / l);\n"
            + "    } else {\n"
            + "        float gradX = step(cornerCoord.y, cornerCoord.x);\n"
            + "        return sign(coord) * float2(gradX, 1.0 - gradX);\n"
            + "    }\n"
            + "}\n";

    /**
     * Kyant0 RoundedRectRefractionShaderString（用于底栏胶囊玻璃外壳）。
     */
    static final String ROUNDED_RECT_REFRACTION_AGSL =
            "uniform shader content;\n"
            + "uniform float2 size;\n"
            + "uniform float2 offset;\n"
            + "uniform float4 cornerRadii;\n"
            + "uniform float refractionHeight;\n"
            + "uniform float refractionAmount;\n"
            + "uniform float depthEffect;\n"
            + "\n"
            + ROUNDED_RECT_SDF
            + "\n"
            + "float circleMap(float x) {\n"
            + "    return 1.0 - sqrt(max(1.0 - x * x, 0.0));\n"
            + "}\n"
            + "\n"
            + "half4 main(float2 coord) {\n"
            + "    float2 halfSize = size * 0.5;\n"
            + "    float2 centeredCoord = (coord + offset) - halfSize;\n"
            + "    float radius = radiusAt(centeredCoord, cornerRadii);\n"
            + "    float sd = sdRoundedRect(centeredCoord, halfSize, radius);\n"
            + "    if (-sd >= refractionHeight) {\n"
            + "        return content.eval(coord);\n"
            + "    }\n"
            + "    sd = min(sd, 0.0);\n"
            + "    float d = circleMap(clamp(1.0 - -sd / max(refractionHeight, 0.001), 0.0, 1.0)) * refractionAmount;\n"
            + "    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));\n"
            + "    float2 depthDir = length(centeredCoord) > 0.001 ? normalize(centeredCoord) : float2(0.0);\n"
            + "    float2 rawGrad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * depthDir;\n"
            + "    float gl = max(length(rawGrad), 0.0001);\n"
            + "    float2 grad = rawGrad / gl;\n"
            + "    float2 refractedCoord = clamp(coord + d * grad, float2(0.5), size - float2(0.5));\n"
            + "    return content.eval(refractedCoord);\n"
            + "}\n";

    /**
     * Kyant0 RoundedRectRefractionWithDispersionShaderString（7 波段棱镜色散，用于悬浮液态透镜）。
     */
    static final String ROUNDED_RECT_REFRACTION_DISPERSION_AGSL =
            "uniform shader content;\n"
            + "uniform float2 size;\n"
            + "uniform float2 offset;\n"
            + "uniform float4 cornerRadii;\n"
            + "uniform float refractionHeight;\n"
            + "uniform float refractionAmount;\n"
            + "uniform float depthEffect;\n"
            + "uniform float chromaticAberration;\n"
            + "\n"
            + ROUNDED_RECT_SDF
            + "\n"
            + "float circleMap(float x) {\n"
            + "    return 1.0 - sqrt(max(1.0 - x * x, 0.0));\n"
            + "}\n"
            + "\n"
            + "half4 main(float2 coord) {\n"
            + "    float2 halfSize = size * 0.5;\n"
            + "    float2 centeredCoord = (coord + offset) - halfSize;\n"
            + "    float radius = radiusAt(centeredCoord, cornerRadii);\n"
            + "    float sd = sdRoundedRect(centeredCoord, halfSize, radius);\n"
            + "    if (-sd >= refractionHeight) {\n"
            + "        return content.eval(coord);\n"
            + "    }\n"
            + "    sd = min(sd, 0.0);\n"
            + "    float d = circleMap(clamp(1.0 - -sd / max(refractionHeight, 0.001), 0.0, 1.0)) * refractionAmount;\n"
            + "    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));\n"
            + "    float2 depthDir = length(centeredCoord) > 0.001 ? normalize(centeredCoord) : float2(0.0);\n"
            + "    float2 rawGrad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * depthDir;\n"
            + "    float gl = max(length(rawGrad), 0.0001);\n"
            + "    float2 grad = rawGrad / gl;\n"
            + "    float2 refractedCoord = coord + d * grad;\n"
            + "    float denom = max(halfSize.x * halfSize.y, 1.0);\n"
            + "    float dispersionIntensity = chromaticAberration * ((centeredCoord.x * centeredCoord.y) / denom);\n"
            + "    float2 dispersedCoord = d * grad * dispersionIntensity;\n"
            + "    float2 maxUV = size - float2(0.5);\n"
            + "    half4 color = half4(0.0);\n"
            + "    half4 red = content.eval(clamp(refractedCoord + dispersedCoord, float2(0.5), maxUV));\n"
            + "    color.r += red.r / 3.5;\n"
            + "    color.a += red.a / 7.0;\n"
            + "    half4 orange = content.eval(clamp(refractedCoord + dispersedCoord * (2.0 / 3.0), float2(0.5), maxUV));\n"
            + "    color.r += orange.r / 3.5;\n"
            + "    color.g += orange.g / 7.0;\n"
            + "    color.a += orange.a / 7.0;\n"
            + "    half4 yellow = content.eval(clamp(refractedCoord + dispersedCoord * (1.0 / 3.0), float2(0.5), maxUV));\n"
            + "    color.r += yellow.r / 3.5;\n"
            + "    color.g += yellow.g / 3.5;\n"
            + "    color.a += yellow.a / 7.0;\n"
            + "    half4 green = content.eval(clamp(refractedCoord, float2(0.5), maxUV));\n"
            + "    color.g += green.g / 3.5;\n"
            + "    color.a += green.a / 7.0;\n"
            + "    half4 cyan = content.eval(clamp(refractedCoord - dispersedCoord * (1.0 / 3.0), float2(0.5), maxUV));\n"
            + "    color.g += cyan.g / 3.5;\n"
            + "    color.b += cyan.b / 3.0;\n"
            + "    color.a += cyan.a / 7.0;\n"
            + "    half4 blue = content.eval(clamp(refractedCoord - dispersedCoord * (2.0 / 3.0), float2(0.5), maxUV));\n"
            + "    color.b += blue.b / 3.0;\n"
            + "    color.a += blue.a / 7.0;\n"
            + "    half4 purple = content.eval(clamp(refractedCoord - dispersedCoord, float2(0.5), maxUV));\n"
            + "    color.r += purple.r / 7.0;\n"
            + "    color.b += purple.b / 3.0;\n"
            + "    color.a += purple.a / 7.0;\n"
            + "    return color;\n"
            + "}\n";

    /**
     * Kyant0 DefaultHighlightShaderString（45° 方向性玻璃边缘高光）。
     */
    static final String DEFAULT_HIGHLIGHT_AGSL =
            "uniform float2 size;\n"
            + "uniform float4 cornerRadii;\n"
            + "layout(color) uniform half4 color;\n"
            + "uniform float angle;\n"
            + "uniform float falloff;\n"
            + "\n"
            + ROUNDED_RECT_SDF
            + "\n"
            + "half4 main(float2 coord) {\n"
            + "    float2 halfSize = size * 0.5;\n"
            + "    float2 centeredCoord = coord - halfSize;\n"
            + "    float radius = radiusAt(centeredCoord, cornerRadii);\n"
            + "    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));\n"
            + "    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);\n"
            + "    float2 normal = float2(cos(angle), sin(angle));\n"
            + "    float d = dot(grad, normal);\n"
            + "    float intensity = pow(abs(d), falloff);\n"
            + "    return color * intensity;\n"
            + "}\n";

    /**
     * Kyant0 vibrancy()：增强背景色彩饱和度（1.5x），避免毛玻璃发灰。
     */
    static RenderEffect createVibrancyEffect() {
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(1.5f);
        return RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(cm));
    }

    private LiquidGlassShaders() {
    }
}
