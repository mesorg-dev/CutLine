struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // amount
    param1: f32, // angle deg
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let rad = radians(u.param1);
    let edge_weight = mix(0.35, 1.0, clamp(length(clamped - vec2<f32>(0.5)) * 1.4142, 0.0, 1.0));
    let offset = vec2<f32>(cos(rad), sin(rad)) * (u.param0 * edge_weight);

    let r = textureSample(u_tex, u_sampler, clamp(clamped + offset, vec2<f32>(0.0), vec2<f32>(1.0))).r;
    let center = textureSample(u_tex, u_sampler, clamped);
    let b = textureSample(u_tex, u_sampler, clamp(clamped - offset, vec2<f32>(0.0), vec2<f32>(1.0))).b;
    return vec4<f32>(r, center.g, b, center.a);
}
