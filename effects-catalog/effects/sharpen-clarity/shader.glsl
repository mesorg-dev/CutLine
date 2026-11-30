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
uniform float uParam0; // amount (0..2)
uniform float uParam1; // contrast_boost (0..0.5)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec2 texel = 1.5 / max(uResolution, vec2(1.0));
    vec4 center = texture(uTexSampler, uv);
    vec3 blur = (
        texture(uTexSampler, clamp(uv + vec2(texel.x, 0.0), 0.0, 1.0)).rgb +
        texture(uTexSampler, clamp(uv - vec2(texel.x, 0.0), 0.0, 1.0)).rgb +
        texture(uTexSampler, clamp(uv + vec2(0.0, texel.y), 0.0, 1.0)).rgb +
        texture(uTexSampler, clamp(uv - vec2(0.0, texel.y), 0.0, 1.0)).rgb
    ) * 0.25;

    vec3 highPass = center.rgb - blur;
    vec3 sharp = center.rgb + highPass * clamp(uParam0, 0.0, 2.5);
    float c = 1.0 + clamp(uParam1, 0.0, 0.8);
    vec3 finalCol = (sharp - 0.5) * c + 0.5;
    outColor = vec4(clamp(finalCol, 0.0, 1.0), center.a);
}
