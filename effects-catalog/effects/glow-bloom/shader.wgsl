struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // threshold
    param1: f32, // intensity
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

fn bright_pass(c: vec3<f32>, th: f32) -> vec3<f32> {
    let l = max(max(c.r, c.g), c.b);
    let w = smoothstep(th, min(th + 0.25, 1.0), l);
    return c * w;
}

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let src = textureSample(u_tex, u_sampler, clamped);
    let texel = vec2<f32>(3.0) / max(u.resolution, vec2<f32>(640.0));

    var bloom = vec3<f32>(0.0);
    bloom += bright_pass(textureSample(u_tex, u_sampler, clamp(clamped + vec2<f32>(texel.x, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).rgb, u.param0);
    bloom += bright_pass(textureSample(u_tex, u_sampler, clamp(clamped - vec2<f32>(texel.x, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).rgb, u.param0);
    bloom += bright_pass(textureSample(u_tex, u_sampler, clamp(clamped + vec2<f32>(0.0, texel.y), vec2<f32>(0.0), vec2<f32>(1.0))).rgb, u.param0);
    bloom += bright_pass(textureSample(u_tex, u_sampler, clamp(clamped - vec2<f32>(0.0, texel.y), vec2<f32>(0.0), vec2<f32>(1.0))).rgb, u.param0);
    bloom = bloom * 0.25;

    let col = src.rgb + bloom * u.param1;
    return vec4<f32>(clamp(col, vec3<f32>(0.0), vec3<f32>(1.0)), src.a);
}
