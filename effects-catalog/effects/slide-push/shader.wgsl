struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // direction 0..3
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let p = clamp(u.progress, 0.0, 1.0);
    let eased = p * p * (3.0 - 2.0 * p);
    let shift = select(-(1.0 - eased), eased, u.is_outgoing > 0.5);
    let dir_idx = i32(clamp(floor(u.param0 + 0.5), 0.0, 3.0));

    var axis = vec2<f32>(1.0, 0.0);
    if (dir_idx == 1) { axis = vec2<f32>(-1.0, 0.0); }
    else if (dir_idx == 2) { axis = vec2<f32>(0.0, 1.0); }
    else if (dir_idx == 3) { axis = vec2<f32>(0.0, -1.0); }

    let sample_uv = clamped + axis * shift;
    let in_bounds = step(0.0, sample_uv.x) * step(sample_uv.x, 1.0) *
                    step(0.0, sample_uv.y) * step(sample_uv.y, 1.0);
    let tex = textureSample(u_tex, u_sampler, clamp(sample_uv, vec2<f32>(0.0), vec2<f32>(1.0)));
    return vec4<f32>(tex.rgb * in_bounds, tex.a);
}
