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
uniform float uParam0; // radius (0..12 px)
uniform float uParam1; // mix (0..1)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec2 texel = clamp(uParam0, 0.0, 16.0) / max(uResolution, vec2(1.0));
    vec4 center = texture(uTexSampler, uv);

    vec3 sum = center.rgb * 4.0;
    sum += texture(uTexSampler, clamp(uv + vec2(texel.x, 0.0), 0.0, 1.0)).rgb * 2.0;
    sum += texture(uTexSampler, clamp(uv - vec2(texel.x, 0.0), 0.0, 1.0)).rgb * 2.0;
    sum += texture(uTexSampler, clamp(uv + vec2(0.0, texel.y), 0.0, 1.0)).rgb * 2.0;
    sum += texture(uTexSampler, clamp(uv - vec2(0.0, texel.y), 0.0, 1.0)).rgb * 2.0;
    sum += texture(uTexSampler, clamp(uv + texel, 0.0, 1.0)).rgb;
    sum += texture(uTexSampler, clamp(uv - texel, 0.0, 1.0)).rgb;
    sum += texture(uTexSampler, clamp(uv + vec2(texel.x, -texel.y), 0.0, 1.0)).rgb;
    sum += texture(uTexSampler, clamp(uv + vec2(-texel.x, texel.y), 0.0, 1.0)).rgb;

    vec3 blurred = sum / 16.0;
    vec3 col = mix(center.rgb, blurred, clamp(uParam1, 0.0, 1.0));
    outColor = vec4(clamp(col, 0.0, 1.0), center.a);
}
