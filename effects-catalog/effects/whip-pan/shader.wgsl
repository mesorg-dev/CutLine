struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // direction
    param1: f32, // blur_amount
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
    let dir_idx = i32(clamp(floor(u.param0 + 0.5), 0.0, 3.0));

    var axis = vec2<f32>(1.0, 0.0);
    if (dir_idx == 1) { axis = vec2<f32>(-1.0, 0.0); }
    else if (dir_idx == 2) { axis = vec2<f32>(0.0, 1.0); }
    else if (dir_idx == 3) { axis = vec2<f32>(0.0, -1.0); }

    let shift = select(-env * 0.85, env * 0.85, u.is_outgoing > 0.5);
    let blur_span = clamp(u.param1, 0.0, 2.0) * 0.065 * env;
    let base_uv = fract(clamped + axis * shift + vec2<f32>(1.0));

    var col = vec3<f32>(0.0);
    var alpha = 1.0;
    for (var i = -2; i <= 2; i = i + 1) {
        let su = fract(base_uv + axis * (f32(i) * blur_span * 0.5) + vec2<f32>(1.0));
        let s = textureSample(u_tex, u_sampler, clamp(su, vec2<f32>(0.0), vec2<f32>(1.0)));
        col = col + s.rgb;
        if (i == 0) { alpha = s.a; }
    }
    return vec4<f32>(clamp(col / 5.0, vec3<f32>(0.0), vec3<f32>(1.0)), alpha);
}
