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
uniform float uParam0; // threshold (0.2 .. 0.95)
uniform float uParam1; // intensity (0.0 .. 1.5)

vec3 brightPass(vec3 c, float th) {
    float l = max(max(c.r, c.g), c.b);
    float w = smoothstep(th, min(th + 0.25, 1.0), l);
    return c * w;
}

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec4 src = texture(uTexSampler, uv);
    vec2 texel = 3.0 / max(uResolution, vec2(640.0));

    vec3 bloom = vec3(0.0);
    bloom += brightPass(texture(uTexSampler, clamp(uv + vec2( texel.x,  0.0), 0.0, 1.0)).rgb, uParam0);
    bloom += brightPass(texture(uTexSampler, clamp(uv + vec2(-texel.x,  0.0), 0.0, 1.0)).rgb, uParam0);
    bloom += brightPass(texture(uTexSampler, clamp(uv + vec2( 0.0,  texel.y), 0.0, 1.0)).rgb, uParam0);
    bloom += brightPass(texture(uTexSampler, clamp(uv + vec2( 0.0, -texel.y), 0.0, 1.0)).rgb, uParam0);
    bloom += brightPass(texture(uTexSampler, clamp(uv + texel * 1.5, 0.0, 1.0)).rgb, uParam0);
    bloom += brightPass(texture(uTexSampler, clamp(uv - texel * 1.5, 0.0, 1.0)).rgb, uParam0);
    bloom += brightPass(texture(uTexSampler, clamp(uv + vec2( texel.x, -texel.y) * 1.5, 0.0, 1.0)).rgb, uParam0);
    bloom += brightPass(texture(uTexSampler, clamp(uv + vec2(-texel.x,  texel.y) * 1.5, 0.0, 1.0)).rgb, uParam0);
    bloom /= 8.0;

    vec3 col = src.rgb + bloom * uParam1;
    outColor = vec4(clamp(col, 0.0, 1.0), src.a);
}
