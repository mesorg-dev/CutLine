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
uniform float uParam0; // intensity (0.0 .. 1.0)
uniform float uParam1; // softness (0.15 .. 1.0)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec4 src = texture(uTexSampler, uv);
    vec2 centered = uv - 0.5;
    float dist = length(centered) * 1.41421356;
    float inner = clamp(0.85 - uParam1 * 0.65, 0.05, 0.9);
    float outer = clamp(inner + max(uParam1 * 0.75, 0.12), inner + 0.05, 1.35);
    float vig = smoothstep(inner, outer, dist);
    vec3 col = src.rgb * (1.0 - vig * clamp(uParam0, 0.0, 1.0));
    outColor = vec4(clamp(col, 0.0, 1.0), src.a);
}
