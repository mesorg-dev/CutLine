struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // strength
    param1: f32, // curve
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let p = clamp(u.progress, 0.0, 1.0);
    let ramp = select(1.0 - p, p, u.is_outgoing > 0.5);
    let envelope = pow(clamp(ramp, 0.0, 1.0), max(u.param1, 0.5));
    let zoom = 1.0 + clamp(u.param0, 0.0, 1.2) * 0.45 * envelope;
    let centered = (clamped - vec2<f32>(0.5)) / zoom + vec2<f32>(0.5);
    let dir = (clamped - vec2<f32>(0.5)) * (0.015 * clamp(u.param0, 0.0, 1.0) * envelope);

    let c0 = textureSample(u_tex, u_sampler, clamp(centered, vec2<f32>(0.0), vec2<f32>(1.0)));
    let c1 = textureSample(u_tex, u_sampler, clamp(centered - dir, vec2<f32>(0.0), vec2<f32>(1.0)));
    let c2 = textureSample(u_tex, u_sampler, clamp(centered - dir * 2.0, vec2<f32>(0.0), vec2<f32>(1.0)));
    return vec4<f32>(clamp((c0.rgb + c1.rgb + c2.rgb) / 3.0, vec3<f32>(0.0), vec3<f32>(1.0)), c0.a);
}
