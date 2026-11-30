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
uniform float uParam0; // direction (0..3)
uniform float uParam1; // blur_amount (0.1..1.5)
uniform float uParam2; // curve (0.6..4.0)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float env = pow(clamp(ramp, 0.0, 1.0), max(uParam2, 0.4));

    int dirIdx = int(clamp(floor(uParam0 + 0.5), 0.0, 3.0));
    vec2 axis = vec2(1.0, 0.0);
    if (dirIdx == 1) axis = vec2(-1.0, 0.0);
    else if (dirIdx == 2) axis = vec2(0.0, 1.0);
    else if (dirIdx == 3) axis = vec2(0.0, -1.0);

    float shift = (uIsOutgoing > 0.5) ? env * 0.85 : -env * 0.85;
    float blurSpan = clamp(uParam1, 0.0, 2.0) * 0.065 * env;
    vec2 baseUv = fract(uv + axis * shift + 1.0);

    vec3 col = vec3(0.0);
    float alpha = 1.0;
    for (int i = -2; i <= 2; i++) {
        vec2 su = fract(baseUv + axis * (float(i) * blurSpan * 0.5) + 1.0);
        vec4 s = texture(uTexSampler, clamp(su, 0.0, 1.0));
        col += s.rgb;
        if (i == 0) alpha = s.a;
    }
    outColor = vec4(clamp(col / 5.0, 0.0, 1.0), alpha);
}
