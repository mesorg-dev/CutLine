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
uniform float uParam0; // strength (0.1 .. 1.0)
uniform float uParam1; // curve (0.6 .. 4.0)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float envelope = pow(clamp(ramp, 0.0, 1.0), max(uParam1, 0.5));
    float zoom = 1.0 + clamp(uParam0, 0.0, 1.2) * 0.45 * envelope;

    vec2 centered = (uv - 0.5) / zoom + 0.5;
    vec2 dir = (uv - 0.5) * (0.015 * clamp(uParam0, 0.0, 1.0) * envelope);

    vec3 c0 = texture(uTexSampler, clamp(centered, 0.0, 1.0)).rgb;
    vec3 c1 = texture(uTexSampler, clamp(centered - dir, 0.0, 1.0)).rgb;
    vec3 c2 = texture(uTexSampler, clamp(centered - dir * 2.0, 0.0, 1.0)).rgb;
    float alpha = texture(uTexSampler, clamp(centered, 0.0, 1.0)).a;

    outColor = vec4(clamp((c0 + c1 + c2) / 3.0, 0.0, 1.0), alpha);
}
