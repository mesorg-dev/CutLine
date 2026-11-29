struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // intensity
    param1: f32, // softness
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let src = textureSample(u_tex, u_sampler, clamped);
    let dist = length(clamped - vec2<f32>(0.5)) * 1.41421356;
    let inner = clamp(0.85 - u.param1 * 0.65, 0.05, 0.9);
    let outer = clamp(inner + max(u.param1 * 0.75, 0.12), inner + 0.05, 1.35);
    let vig = smoothstep(inner, outer, dist);
    let col = src.rgb * (1.0 - vig * clamp(u.param0, 0.0, 1.0));
    return vec4<f32>(clamp(col, vec3<f32>(0.0), vec3<f32>(1.0)), src.a);
}
