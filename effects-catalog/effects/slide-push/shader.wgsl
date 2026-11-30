struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // direction 0..3
    param1: f32, // curve
    param2: f32, // blur_amount
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let p = clamp(u.progress, 0.0, 1.0);
    let ramp = select(1.0 - p, p, u.is_outgoing > 0.5);
    let shaped = pow(clamp(ramp, 0.0, 1.0), max(u.param1, 0.4));
    let shift = select(-shaped, shaped, u.is_outgoing > 0.5);
    let dir_idx = i32(clamp(floor(u.param0 + 0.5), 0.0, 3.0));

    var axis = vec2<f32>(1.0, 0.0);
    if (dir_idx == 1) { axis = vec2<f32>(-1.0, 0.0); }
    else if (dir_idx == 2) { axis = vec2<f32>(0.0, 1.0); }
    else if (dir_idx == 3) { axis = vec2<f32>(0.0, -1.0); }

    let base_uv = clamped + axis * shift;
    let blur_step = clamp(u.param2, 0.0, 1.0) * 0.025 * shaped;
    var accum = vec3<f32>(0.0);
    var alpha = 0.0;
    for (var i = -1; i <= 1; i = i + 1) {
        let su = base_uv + axis * (f32(i) * blur_step);
        let inside = step(0.0, su.x) * step(su.x, 1.0) * step(0.0, su.y) * step(su.y, 1.0);
        let s = textureSample(u_tex, u_sampler, clamp(su, vec2<f32>(0.0), vec2<f32>(1.0)));
        accum = accum + s.rgb * inside;
        if (i == 0) { alpha = s.a * inside; }
    }
    return vec4<f32>(clamp(accum / 3.0, vec3<f32>(0.0), vec3<f32>(1.0)), alpha);
}
