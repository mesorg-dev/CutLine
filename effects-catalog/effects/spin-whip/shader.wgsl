struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // angle_deg
    param1: f32, // direction
    param2: f32, // blur_amount
    param3: f32, // curve
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

fn rotate_metric(d: vec2<f32>, aspect: f32, rad: f32, zoom: f32) -> vec2<f32> {
    let m = vec2<f32>(d.x * aspect, d.y);
    let c = cos(rad);
    let s = sin(rad);
    let r = vec2<f32>(m.x * c - m.y * s, m.x * s + m.y * c) / max(zoom, 1.0);
    return vec2<f32>(r.x / aspect, r.y) + vec2<f32>(0.5);
}

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let aspect = max(u.resolution.x, 1.0) / max(u.resolution.y, 1.0);
    let p = clamp(u.progress, 0.0, 1.0);
    let ramp = select(1.0 - p, p, u.is_outgoing > 0.5);
    let env = pow(clamp(ramp, 0.0, 1.0), max(u.param3, 0.4));
    let dir = select(-1.0, 1.0, u.param1 >= 0.0);
    let sign_phase = select(-dir, dir, u.is_outgoing > 0.5);
    let rad = radians(clamp(u.param0, 0.0, 360.0)) * env * sign_phase;
    let zoom = 1.0 + 0.45 * abs(sin(rad)) + 0.25 * env;
    let d = clamped - vec2<f32>(0.5);
    let blur_span = clamp(u.param2, 0.0, 1.0) * 0.14 * env;

    var col = vec3<f32>(0.0);
    var alpha = 1.0;
    for (var i = -1; i <= 1; i = i + 1) {
        let su = clamp(rotate_metric(d, aspect, rad + f32(i) * blur_span, zoom), vec2<f32>(0.0), vec2<f32>(1.0));
        let s = textureSample(u_tex, u_sampler, su);
        col = col + s.rgb;
        if (i == 0) { alpha = s.a; }
    }
    return vec4<f32>(clamp(col / 3.0, vec3<f32>(0.0), vec3<f32>(1.0)), alpha);
}
