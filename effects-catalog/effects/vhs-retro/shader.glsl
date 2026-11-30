#version 300 es
precision mediump float;

in vec2 vTexSamplingCoord;
out vec4 outColor;

uniform sampler2D uTexSampler;
uniform float uTimeSec;
uniform float uDurationSec;
uniform float uProgress;
uniform float uIsOutgoing;
uniform vec2 uResolution;
uniform float uParam0; // scanlines
uniform float uParam1; // chroma_shift
uniform float uParam2; // noise
uniform float uParam3; // vignette

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float shift = clamp(uParam1, 0.0, 0.05);
    float wobble = sin(uv.y * 40.0 + uTimeSec * 9.0) * 0.0012;
    vec2 baseUv = vec2(clamp(uv.x + wobble, 0.0, 1.0), uv.y);

    float r = texture(uTexSampler, clamp(baseUv + vec2(shift, 0.0), 0.0, 1.0)).r;
    vec4 gSample = texture(uTexSampler, baseUv);
    float b = texture(uTexSampler, clamp(baseUv - vec2(shift, 0.0), 0.0, 1.0)).b;
    vec3 col = vec3(r, gSample.g, b);

    float line = 0.5 + 0.5 * sin(uv.y * max(uResolution.y, 240.0) * 1.15);
    col *= 1.0 - clamp(uParam0, 0.0, 0.9) * 0.45 * (1.0 - line);

    float grain = (hash12(uv * 500.0 + vec2(uTimeSec * 37.0, uTimeSec * 19.0)) - 0.5) * clamp(uParam2, 0.0, 0.6);
    col += grain;

    float d = length(uv - 0.5);
    float vig = 1.0 - smoothstep(0.35, 0.85, d) * clamp(uParam3, 0.0, 1.0);
    col *= vig;

    outColor = vec4(clamp(col, 0.0, 1.0), gSample.a);
}
