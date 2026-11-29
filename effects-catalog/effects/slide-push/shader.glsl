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

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float p = clamp(uProgress, 0.0, 1.0);
    // Smooth ease-in-out
    float eased = p * p * (3.0 - 2.0 * p);
    float shift = (uIsOutgoing > 0.5) ? eased : -(1.0 - eased);

    int dirIdx = int(clamp(floor(uParam0 + 0.5), 0.0, 3.0));
    vec2 axis = vec2(1.0, 0.0);
    if (dirIdx == 1) axis = vec2(-1.0, 0.0);
    else if (dirIdx == 2) axis = vec2(0.0, 1.0);
    else if (dirIdx == 3) axis = vec2(0.0, -1.0);

    vec2 sampleUv = uv + axis * shift;
    float inBounds = step(0.0, sampleUv.x) * step(sampleUv.x, 1.0) *
                     step(0.0, sampleUv.y) * step(sampleUv.y, 1.0);
    vec4 tex = texture(uTexSampler, clamp(sampleUv, 0.0, 1.0));
    outColor = vec4(tex.rgb * inBounds, tex.a);
}
