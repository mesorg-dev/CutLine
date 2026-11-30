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
uniform float uParam0; // mode: 0=off, 1=horiz, 2=vert, 3=4x kaleidoscope
uniform float uParam1; // offset (-0.5..0.5)

float mirrorCoord(float x) {
    float p = mod(x, 2.0);
    return (p > 1.0) ? (2.0 - p) : p;
}

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    int mode = int(clamp(floor(uParam0 + 0.5), 0.0, 3.0));
    float off = clamp(uParam1, -0.5, 0.5);

    vec2 sampleUv = uv;
    if (mode == 1) {
        sampleUv.x = 0.5 - abs(uv.x - 0.5);
        sampleUv.x = mirrorCoord(sampleUv.x + off + 1.0);
    } else if (mode == 2) {
        sampleUv.y = 0.5 - abs(uv.y - 0.5);
        sampleUv.y = mirrorCoord(sampleUv.y + off + 1.0);
    } else if (mode == 3) {
        sampleUv = vec2(
            mirrorCoord(abs(uv.x - 0.5) * 2.0 + off + 1.0),
            mirrorCoord(abs(uv.y - 0.5) * 2.0 + off + 1.0)
        );
    }
    outColor = texture(uTexSampler, clamp(sampleUv, 0.0, 1.0));
}
