struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // intensity
    param1: f32, // rgb_split
    param2: f32, // slices
    param3: f32, // speed
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

fn hash12(p: vec2<f32>) -> f32 {
    var p3 = fract(vec3<f32>(p.x, p.y, p.x) * 0.1031);
    p3 = p3 + dot(p3, p3.yzx + vec3<f32>(33.33));
    return fract((p3.x + p3.y) * p3.z);
}

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let p = clamp(u.progress, 0.0, 1.0);
    let ramp = select(1.0 - p, p, u.is_outgoing > 0.5);
    let env = ramp * ramp * clamp(u.param0, 0.0, 1.2);

    let slice_count = max(u.param2, 2.0);
    let t_bucket = floor(u.time_sec * max(u.param3, 1.0));
    let row_id = floor(clamped.y * slice_count);
    let n = hash12(vec2<f32>(row_id, t_bucket)) * 2.0 - 1.0;
    let trigger = step(0.45, hash12(vec2<f32>(row_id * 3.1, t_bucket + 7.0)));

    let shift_x = n * trigger * 0.12 * env;
    let rgb_off = clamp(u.param1, 0.0, 0.15) * env;
    let base_uv = vec2<f32>(fract(clamped.x + shift_x + 1.0), clamped.y);

    let r = textureSample(u_tex, u_sampler, clamp(base_uv + vec2<f32>(rgb_off, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).r;
    let g_s = textureSample(u_tex, u_sampler, clamp(base_uv, vec2<f32>(0.0), vec2<f32>(1.0)));
    let b = textureSample(u_tex, u_sampler, clamp(base_uv - vec2<f32>(rgb_off, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).b;
    return vec4<f32>(clamp(vec3<f32>(r, g_s.g, b), vec3<f32>(0.0), vec3<f32>(1.0)), g_s.a);
}
