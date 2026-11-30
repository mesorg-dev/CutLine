struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // amount
    param1: f32, // zoom_punch
    param2: f32, // curve
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let p = clamp(u.progress, 0.0, 1.0);
    let ramp = select(1.0 - p, p, u.is_outgoing > 0.5);
    let env = pow(clamp(ramp, 0.0, 1.0), max(u.param2, 0.4));
    let zoom = 1.0 + clamp(u.param1, 0.0, 1.0) * 0.35 * env;
    let base_uv = (clamped - vec2<f32>(0.5)) / zoom + vec2<f32>(0.5);
    let split_vec = (clamped - vec2<f32>(0.5)) * (clamp(u.param0, 0.0, 0.12) * 1.8 * env);

    let r = textureSample(u_tex, u_sampler, clamp(base_uv + split_vec, vec2<f32>(0.0), vec2<f32>(1.0))).r;
    let g_s = textureSample(u_tex, u_sampler, clamp(base_uv, vec2<f32>(0.0), vec2<f32>(1.0)));
    let b = textureSample(u_tex, u_sampler, clamp(base_uv - split_vec, vec2<f32>(0.0), vec2<f32>(1.0))).b;
    return vec4<f32>(clamp(vec3<f32>(r, g_s.g, b), vec3<f32>(0.0), vec3<f32>(1.0)), g_s.a);
}
