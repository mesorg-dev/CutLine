struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // mix
    param1: f32, // contrast
    param2: f32, // grain
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

fn hash12(p: vec2<f32>) -> f32 {
    var p3 = fract(vec3<f32>(p.x, p.y, p.x) * 0.1031);
    p3 = p3 + dot(p3, p3.yzx + vec3<f32>(33.33));
    return fract((p3.x + p3.y) * p3.z);
}

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let src = textureSample(u_tex, u_sampler, clamped);
    let luma = dot(src.rgb, vec3<f32>(0.299, 0.587, 0.114));
    let mono = clamp(vec3<f32>((luma - 0.5) * u.param1 + 0.5), vec3<f32>(0.0), vec3<f32>(1.0));
    var col = mix(src.rgb, mono, clamp(u.param0, 0.0, 1.0));
    let noise = hash12(clamped * max(u.resolution, vec2<f32>(640.0)) + vec2<f32>(fract(u.time_sec) * 197.0)) - 0.5;
    col = col + vec3<f32>(noise * u.param2);
    return vec4<f32>(clamp(col, vec3<f32>(0.0), vec3<f32>(1.0)), src.a);
}
