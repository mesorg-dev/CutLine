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
uniform float uParam0; // strength (0.1 .. 1.5)
uniform float uParam1; // blur_amount (0.0 .. 1.5)
uniform float uParam2; // curve (0.5 .. 4.0)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float env = pow(clamp(ramp, 0.0, 1.0), max(uParam2, 0.4));

    float zoom = 1.0 + clamp(uParam0, 0.0, 2.0) * 0.65 * env;
    vec2 centerUv = (uv - 0.5) / zoom + 0.5;
    vec2 ray = (centerUv - 0.5) * (0.045 * clamp(uParam1, 0.0, 2.0) * env);

    vec3 col = vec3(0.0);
    float alpha = 1.0;
    for (int i = 0; i < 6; i++) {
        float t = float(i) / 5.0;
        vec2 su = clamp(centerUv - ray * t, 0.0, 1.0);
        vec4 s = texture(uTexSampler, su);
        col += s.rgb;
        if (i == 0) alpha = s.a;
    }
    outColor = vec4(clamp(col / 6.0, 0.0, 1.0), alpha);
}
