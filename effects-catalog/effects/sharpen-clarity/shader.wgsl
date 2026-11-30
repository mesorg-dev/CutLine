struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // amount
    param1: f32, // contrast_boost
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let texel = 1.5 / max(u.resolution, vec2<f32>(1.0));
    let center = textureSample(u_tex, u_sampler, clamped);
    let blur = (
        textureSample(u_tex, u_sampler, clamp(clamped + vec2<f32>(texel.x, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).rgb +
        textureSample(u_tex, u_sampler, clamp(clamped - vec2<f32>(texel.x, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).rgb +
        textureSample(u_tex, u_sampler, clamp(clamped + vec2<f32>(0.0, texel.y), vec2<f32>(0.0), vec2<f32>(1.0))).rgb +
        textureSample(u_tex, u_sampler, clamp(clamped - vec2<f32>(0.0, texel.y), vec2<f32>(0.0), vec2<f32>(1.0))).rgb
    ) * 0.25;
    let sharp = center.rgb + (center.rgb - blur) * clamp(u.param0, 0.0, 2.5);
    let c = 1.0 + clamp(u.param1, 0.0, 0.8);
    let final_col = (sharp - vec3<f32>(0.5)) * c + vec3<f32>(0.5);
    return vec4<f32>(clamp(final_col, vec3<f32>(0.0), vec3<f32>(1.0)), center.a);
}
