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
uniform float uParam0; // intensity (0.2 .. 1.0)
uniform float uParam1; // curve (0.5 .. 4.0)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec4 src = texture(uTexSampler, uv);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float flash = pow(clamp(ramp, 0.0, 1.0), max(uParam1, 0.2)) * clamp(uParam0, 0.0, 1.0);
    vec3 col = mix(src.rgb, vec3(1.0), flash);
    outColor = vec4(clamp(col, 0.0, 1.0), src.a);
}
