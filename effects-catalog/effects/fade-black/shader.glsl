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
uniform float uParam0; // hardness (0.5 .. 3.0)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec4 src = texture(uTexSampler, uv);
    float p = clamp(uProgress, 0.0, 1.0);
    float vis = (uIsOutgoing > 0.5) ? (1.0 - p) : p;
    float gain = pow(clamp(vis, 0.0, 1.0), max(uParam0, 0.2));
    outColor = vec4(src.rgb * gain, src.a);
}
