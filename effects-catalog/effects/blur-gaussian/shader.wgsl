struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // radius
    param1: f32, // mix
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let texel = clamp(u.param0, 0.0, 16.0) / max(u.resolution, vec2<f32>(1.0));
    let center = textureSample(u_tex, u_sampler, clamped);

    var sum = center.rgb * 4.0;
    sum = sum + textureSample(u_tex, u_sampler, clamp(clamped + vec2<f32>(texel.x, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).rgb * 2.0;
    sum = sum + textureSample(u_tex, u_sampler, clamp(clamped - vec2<f32>(texel.x, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).rgb * 2.0;
    sum = sum + textureSample(u_tex, u_sampler, clamp(clamped + vec2<f32>(0.0, texel.y), vec2<f32>(0.0), vec2<f32>(1.0))).rgb * 2.0;
    sum = sum + textureSample(u_tex, u_sampler, clamp(clamped - vec2<f32>(0.0, texel.y), vec2<f32>(0.0), vec2<f32>(1.0))).rgb * 2.0;
    sum = sum + textureSample(u_tex, u_sampler, clamp(clamped + texel, vec2<f32>(0.0), vec2<f32>(1.0))).rgb;
    sum = sum + textureSample(u_tex, u_sampler, clamp(clamped - texel, vec2<f32>(0.0), vec2<f32>(1.0))).rgb;
    sum = sum + textureSample(u_tex, u_sampler, clamp(clamped + vec2<f32>(texel.x, -texel.y), vec2<f32>(0.0), vec2<f32>(1.0))).rgb;
    sum = sum + textureSample(u_tex, u_sampler, clamp(clamped + vec2<f32>(-texel.x, texel.y), vec2<f32>(0.0), vec2<f32>(1.0))).rgb;

    let blurred = sum / 16.0;
    let col = mix(center.rgb, blurred, clamp(u.param1, 0.0, 1.0));
    return vec4<f32>(clamp(col, vec3<f32>(0.0), vec3<f32>(1.0)), center.a);
}
