struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // amplitude
    param1: f32, // frequency
    param2: f32, // rotation_amt
    param3: f32, // zoom_fix
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let aspect = max(u.resolution.x, 1.0) / max(u.resolution.y, 1.0);
    let freq = max(u.param1, 0.5);
    let amp = clamp(u.param0, 0.0, 0.12);

    let jitter = vec2<f32>(
        sin(u.time_sec * freq * 1.13 + 0.4) * 0.7 + cos(u.time_sec * freq * 2.11) * 0.3,
        cos(u.time_sec * freq * 1.37 + 1.2) * 0.7 + sin(u.time_sec * freq * 1.91) * 0.3
    ) * amp;

    let rot_deg = sin(u.time_sec * freq * 0.89 + 0.7) * clamp(u.param2, 0.0, 12.0);
    let rad = radians(rot_deg);
    let c = cos(rad);
    let s = sin(rad);

    let safe_zoom = max(u.param3, 1.0) + amp * 1.5;
    let m = vec2<f32>((clamped.x - 0.5) * aspect, clamped.y - 0.5);
    let r = vec2<f32>(m.x * c - m.y * s, m.x * s + m.y * c) / safe_zoom;
    let sample_uv = vec2<f32>(r.x / aspect, r.y) + vec2<f32>(0.5) + jitter;
    return textureSample(u_tex, u_sampler, clamp(sample_uv, vec2<f32>(0.0), vec2<f32>(1.0)));
}
