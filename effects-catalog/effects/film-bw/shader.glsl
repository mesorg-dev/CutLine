#version 300 es
precision highp float;

in vec2 vTexSamplingCoord;
out vec4 outColor;

uniform sampler2D uTexSampler;
uniform float uTimeSec;
uniform float uDurationSec;
uniform float uProgress;
uniform float uIsOutgoing;
uniform vec2 uResolution;
uniform float uParam0; // mix (0.0 .. 1.0)
uniform float uParam1; // contrast (0.7 .. 1.8)
uniform float uParam2; // grain (0.0 .. 0.35)

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec4 src = texture(uTexSampler, uv);
    float luma = dot(src.rgb, vec3(0.299, 0.587, 0.114));
    vec3 mono = vec3((luma - 0.5) * uParam1 + 0.5);
    vec3 col = mix(src.rgb, clamp(mono, 0.0, 1.0), clamp(uParam0, 0.0, 1.0));

    float noise = hash12(uv * max(uResolution, vec2(640.0)) + vec2(fract(uTimeSec) * 197.0)) - 0.5;
    col += noise * uParam2;

    outColor = vec4(clamp(col, 0.0, 1.0), src.a);
}
