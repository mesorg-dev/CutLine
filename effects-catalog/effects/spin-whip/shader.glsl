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
uniform float uParam0; // angle_deg (15 .. 180)
uniform float uParam1; // direction (-1 or +1)
uniform float uParam2; // blur_amount (0 .. 1)
uniform float uParam3; // curve (0.6 .. 4.0)

vec2 rotateMetric(vec2 d, float aspect, float rad, float zoom) {
    vec2 m = vec2(d.x * aspect, d.y);
    float c = cos(rad);
    float s = sin(rad);
    vec2 r = vec2(m.x * c - m.y * s, m.x * s + m.y * c) / max(zoom, 1.0);
    return vec2(r.x / aspect, r.y) + 0.5;
}

void main() {
    vec2 uv = clamp(vTexSamplingCoord, 0.0, 1.0);
    float aspect = max(uResolution.x, 1.0) / max(uResolution.y, 1.0);
    float p = clamp(uProgress, 0.0, 1.0);
    float ramp = (uIsOutgoing > 0.5) ? p : (1.0 - p);
    float env = pow(clamp(ramp, 0.0, 1.0), max(uParam3, 0.4));

    float dir = (uParam1 >= 0.0) ? 1.0 : -1.0;
    float signPhase = (uIsOutgoing > 0.5) ? dir : -dir;
    float rad = radians(clamp(uParam0, 0.0, 360.0)) * env * signPhase;
    // Auto-zoom proportional to rotation angle so no black corners leak
    float zoom = 1.0 + 0.45 * abs(sin(rad)) + 0.25 * env;

    vec2 d = uv - 0.5;
    float blurSpan = clamp(uParam2, 0.0, 1.0) * 0.14 * env;
    vec3 col = vec3(0.0);
    float alpha = 1.0;
    for (int i = -1; i <= 1; i++) {
        vec2 su = clamp(rotateMetric(d, aspect, rad + float(i) * blurSpan, zoom), 0.0, 1.0);
        vec4 s = texture(uTexSampler, su);
        col += s.rgb;
        if (i == 0) alpha = s.a;
    }
    outColor = vec4(clamp(col / 3.0, 0.0, 1.0), alpha);
}
