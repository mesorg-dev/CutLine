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
uniform float uParam0; // softness (0.005..0.35)
uniform float uParam1; // invert (0..1)
uniform float uParam2; // curve (0.5..3.0)

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    vec4 src = texture(uTexSampler, uv);
    float aspect = max(uResolution.x, 1.0) / max(uResolution.y, 1.0);
    vec2 d = (uv - 0.5) * vec2(aspect, 1.0);
    float maxR = length(vec2(aspect * 0.5, 0.5)) + 0.05;
    float dist = length(d) / maxR;

    float p = clamp(uProgress, 0.0, 1.0);
    float vis = (uIsOutgoing > 0.5) ? (1.0 - p) : p;
    float radius = pow(clamp(vis, 0.0, 1.0), max(uParam2, 0.4));
    float soft = clamp(uParam0, 0.005, 0.4);
    float mask = 1.0 - smoothstep(radius - soft, radius + soft, dist);
    if (uParam1 >= 0.5) {
        mask = 1.0 - mask;
    }
    outColor = vec4(src.rgb * mask, src.a);
}
