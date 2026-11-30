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
uniform float uParam0; // direction: 0=left, 1=right, 2=up, 3=down
uniform float uParam1; // curve (0.6 .. 3.5)
uniform float uParam2; // blur_amount (0.0 .. 1.0)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float shaped = pow(clamp(ramp, 0.0, 1.0), max(uParam1, 0.4));
    float shift = (uIsOutgoing > 0.5) ? shaped : -shaped;

    int dirIdx = int(clamp(floor(uParam0 + 0.5), 0.0, 3.0));
    vec2 axis = vec2(1.0, 0.0);
    if (dirIdx == 1) axis = vec2(-1.0, 0.0);
    else if (dirIdx == 2) axis = vec2(0.0, 1.0);
    else if (dirIdx == 3) axis = vec2(0.0, -1.0);

    vec2 baseUv = uv + axis * shift;
    float blurStep = clamp(uParam2, 0.0, 1.0) * 0.025 * shaped;
    vec3 accum = vec3(0.0);
    float alpha = 0.0;
    for (int i = -1; i <= 1; i++) {
        vec2 su = baseUv + axis * (float(i) * blurStep);
        float inside = step(0.0, su.x) * step(su.x, 1.0) * step(0.0, su.y) * step(su.y, 1.0);
        vec4 s = texture(uTexSampler, clamp(su, 0.0, 1.0));
        accum += s.rgb * inside;
        if (i == 0) alpha = s.a * inside;
    }
    outColor = vec4(clamp(accum / 3.0, 0.0, 1.0), alpha);
}
