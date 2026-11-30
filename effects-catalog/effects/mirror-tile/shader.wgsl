struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // mode 0..3
    param1: f32, // offset
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

fn mirror_coord(x: f32) -> f32 {
    let p = x - 2.0 * floor(x / 2.0);
    return select(p, 2.0 - p, p > 1.0);
}

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let mode = i32(clamp(floor(u.param0 + 0.5), 0.0, 3.0));
    let off = clamp(u.param1, -0.5, 0.5);

    var sample_uv = clamped;
    if (mode == 1) {
        sample_uv.x = mirror_coord((0.5 - abs(clamped.x - 0.5)) + off + 1.0);
    } else if (mode == 2) {
        sample_uv.y = mirror_coord((0.5 - abs(clamped.y - 0.5)) + off + 1.0);
    } else if (mode == 3) {
        sample_uv = vec2<f32>(
            mirror_coord(abs(clamped.x - 0.5) * 2.0 + off + 1.0),
            mirror_coord(abs(clamped.y - 0.5) * 2.0 + off + 1.0)
        );
    }
    return textureSample(u_tex, u_sampler, clamp(sample_uv, vec2<f32>(0.0), vec2<f32>(1.0)));
}
