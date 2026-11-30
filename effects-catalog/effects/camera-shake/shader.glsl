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
uniform float uParam0; // amplitude
uniform float uParam1; // frequency
uniform float uParam2; // rotation_amt (deg)
uniform float uParam3; // zoom_fix

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float aspect = max(uResolution.x, 1.0) / max(uResolution.y, 1.0);
    float freq = max(uParam1, 0.5);
    float amp = clamp(uParam0, 0.0, 0.12);

    vec2 jitter = vec2(
        sin(uTimeSec * freq * 1.13 + 0.4) * 0.7 + cos(uTimeSec * freq * 2.11) * 0.3,
        cos(uTimeSec * freq * 1.37 + 1.2) * 0.7 + sin(uTimeSec * freq * 1.91) * 0.3
    ) * amp;

    float rotDeg = sin(uTimeSec * freq * 0.89 + 0.7) * clamp(uParam2, 0.0, 12.0);
    float rad = radians(rotDeg);
    float c = cos(rad);
    float s = sin(rad);

    float safeZoom = max(uParam3, 1.0) + amp * 1.5;
    vec2 m = vec2((uv.x - 0.5) * aspect, uv.y - 0.5);
    vec2 r = vec2(m.x * c - m.y * s, m.x * s + m.y * c) / safeZoom;
    vec2 sampleUv = vec2(r.x / aspect, r.y) + 0.5 + jitter;
    outColor = texture(uTexSampler, clamp(sampleUv, 0.0, 1.0));
}
