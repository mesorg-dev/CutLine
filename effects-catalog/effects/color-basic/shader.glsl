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
uniform float uParam0; // exposure (-1.5 .. 1.5)
uniform float uParam1; // contrast (0.5 .. 1.8)
uniform float uParam2; // saturation (0.0 .. 2.0)
uniform float uParam3; // temperature (-1.0 .. 1.0)

void main() {
    vec4 src = texture(uTexSampler, clamp(vTexSamplingCoord, 0.0, 1.0));
    vec3 col = src.rgb;

    // Exposure in EV stops
    col *= exp2(uParam0);

    // Contrast around mid-gray
    col = (col - 0.5) * uParam1 + 0.5;

    // Saturation via Rec.709 luminance
    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
    col = mix(vec3(luma), col, uParam2);

    // Warm/cool white balance shift
    col.r += uParam3 * 0.12;
    col.b -= uParam3 * 0.12;

    outColor = vec4(clamp(col, 0.0, 1.0), src.a);
}
