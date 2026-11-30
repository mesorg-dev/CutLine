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
uniform float uParam0; // amplitude (0.005 .. 0.08)
uniform float uParam1; // frequency (8.0 .. 50.0)
uniform float uParam2; // curve (0.5 .. 4.0)
uniform float uParam3; // zoom_compensate (0.0 .. 1.5)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float env = pow(clamp(ramp, 0.0, 1.0), max(uParam2, 0.4));
    float amp = clamp(uParam0, 0.0, 0.1) * env;
    float phase = uTimeSec * max(uParam1, 1.0);

    vec2 jitter = vec2(
        sin(phase * 1.73 + 0.5),
        cos(phase * 2.31 + 1.1)
    ) * amp;

    // Safety zoom proportional to amplitude so edges never expose black bars
    float marginZoom = 1.0 + amp * 2.2 * clamp(uParam3, 0.0, 2.0);
    vec2 sampleUv = (uv - 0.5) / marginZoom + 0.5 + jitter;
    outColor = texture(uTexSampler, clamp(sampleUv, 0.0, 1.0));
}
