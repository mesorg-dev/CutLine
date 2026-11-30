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
uniform float uParam0; // intensity (0.1..1.0)
uniform float uParam1; // hue (0.0..1.0)
uniform float uParam2; // saturation (0.0..1.0)
uniform float uParam3; // curve (0.5..4.0)

vec3 hsv2rgb(vec3 c) {
    vec3 p = abs(fract(c.xxx + vec3(0.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0);
    vec3 rgb = clamp(p - 1.0, 0.0, 1.0);
    return c.z * mix(vec3(1.0), rgb, c.y);
}

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec4 src = texture(uTexSampler, uv);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float env = pow(clamp(ramp, 0.0, 1.0), max(uParam3, 0.4)) * clamp(uParam0, 0.0, 1.0);
    vec3 tint = hsv2rgb(vec3(fract(uParam1), clamp(uParam2, 0.0, 1.0), 1.0));
    vec3 col = mix(src.rgb, tint, env);
    outColor = vec4(clamp(col, 0.0, 1.0), src.a);
}
