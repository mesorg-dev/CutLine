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
uniform float uParam0; // block_size (2..64)
uniform float uParam1; // mix (0..1)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec4 orig = texture(uTexSampler, uv);
    vec2 res = max(uResolution, vec2(1.0));
    float block = clamp(uParam0, 1.0, 128.0);
    vec2 grid = max(res / block, vec2(1.0));
    vec2 pixUv = (floor(uv * grid) + 0.5) / grid;
    vec3 mosaic = texture(uTexSampler, clamp(pixUv, 0.0, 1.0)).rgb;
    vec3 col = mix(orig.rgb, mosaic, clamp(uParam1, 0.0, 1.0));
    outColor = vec4(clamp(col, 0.0, 1.0), orig.a);
}
