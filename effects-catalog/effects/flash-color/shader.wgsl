struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // intensity
    param1: f32, // hue
    param2: f32, // saturation
    param3: f32, // curve
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

fn hsv2rgb(c: vec3<f32>) -> vec3<f32> {
    let p = abs(fract(c.xxx + vec3<f32>(0.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - vec3<f32>(3.0));
    let rgb = clamp(p - vec3<f32>(1.0), vec3<f32>(0.0), vec3<f32>(1.0));
    return c.z * mix(vec3<f32>(1.0), rgb, c.y);
}

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let src = textureSample(u_tex, u_sampler, clamped);
    let p = clamp(u.progress, 0.0, 1.0);
    let ramp = select(1.0 - p, p, u.is_outgoing > 0.5);
    let env = pow(clamp(ramp, 0.0, 1.0), max(u.param3, 0.4)) * clamp(u.param0, 0.0, 1.0);
    let tint = hsv2rgb(vec3<f32>(fract(u.param1), clamp(u.param2, 0.0, 1.0), 1.0));
    let col = mix(src.rgb, tint, env);
    return vec4<f32>(clamp(col, vec3<f32>(0.0), vec3<f32>(1.0)), src.a);
}
