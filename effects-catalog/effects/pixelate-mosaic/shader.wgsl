struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // block_size
    param1: f32, // mix
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let orig = textureSample(u_tex, u_sampler, clamped);
    let res = max(u.resolution, vec2<f32>(1.0));
    let block = clamp(u.param0, 1.0, 128.0);
    let grid = max(res / block, vec2<f32>(1.0));
    let pix_uv = (floor(clamped * grid) + vec2<f32>(0.5)) / grid;
    let mosaic = textureSample(u_tex, u_sampler, clamp(pix_uv, vec2<f32>(0.0), vec2<f32>(1.0))).rgb;
    let col = mix(orig.rgb, mosaic, clamp(u.param1, 0.0, 1.0));
    return vec4<f32>(clamp(col, vec3<f32>(0.0), vec3<f32>(1.0)), orig.a);
}
