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
uniform float uParam1; // rgb_split (0.005..0.08)
uniform float uParam2; // slices (4..36)
uniform float uParam3; // speed (5..60)

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float env = ramp * ramp * clamp(uParam0, 0.0, 1.2);

    float sliceCount = max(uParam2, 2.0);
    float tBucket = floor(uTimeSec * max(uParam3, 1.0));
    float rowId = floor(uv.y * sliceCount);
    float n = hash12(vec2(rowId, tBucket)) * 2.0 - 1.0;
    float trigger = step(0.45, hash12(vec2(rowId * 3.1, tBucket + 7.0)));

    float shiftX = n * trigger * 0.12 * env;
    float rgbOff = clamp(uParam1, 0.0, 0.15) * env;
    vec2 baseUv = vec2(fract(uv.x + shiftX + 1.0), uv.y);

    float r = texture(uTexSampler, clamp(baseUv + vec2(rgbOff, 0.0), 0.0, 1.0)).r;
    vec4 gSample = texture(uTexSampler, clamp(baseUv, 0.0, 1.0));
    float b = texture(uTexSampler, clamp(baseUv - vec2(rgbOff, 0.0), 0.0, 1.0)).b;
    outColor = vec4(clamp(vec3(r, gSample.g, b), 0.0, 1.0), gSample.a);
}
