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
uniform float uParam0; // amount (0.0 .. 0.03)
uniform float uParam1; // angle (0 .. 360 deg)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float rad = radians(uParam1);
    vec2 dir = vec2(cos(rad), sin(rad)) * uParam0;
    float edgeWeight = mix(0.35, 1.0, clamp(length(uv - 0.5) * 1.4142, 0.0, 1.0));
    vec2 offset = dir * edgeWeight;

    float r = texture(uTexSampler, clamp(uv + offset, 0.0, 1.0)).r;
    vec4 center = texture(uTexSampler, uv);
    float b = texture(uTexSampler, clamp(uv - offset, 0.0, 1.0)).b;

    outColor = vec4(r, center.g, b, center.a);
}
