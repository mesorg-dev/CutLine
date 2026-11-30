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
uniform float uParam0; // amount (0.005..0.09)
uniform float uParam1; // zoom_punch (0.0..0.8)
uniform float uParam2; // curve (0.6..4.0)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float env = pow(clamp(ramp, 0.0, 1.0), max(uParam2, 0.4));

    float zoom = 1.0 + clamp(uParam1, 0.0, 1.0) * 0.35 * env;
    vec2 baseUv = (uv - 0.5) / zoom + 0.5;
    vec2 splitVec = (uv - 0.5) * (clamp(uParam0, 0.0, 0.12) * 1.8 * env);

    float r = texture(uTexSampler, clamp(baseUv + splitVec, 0.0, 1.0)).r;
    vec4 gSample = texture(uTexSampler, clamp(baseUv, 0.0, 1.0));
    float b = texture(uTexSampler, clamp(baseUv - splitVec, 0.0, 1.0)).b;
    outColor = vec4(clamp(vec3(r, gSample.g, b), 0.0, 1.0), gSample.a);
}
