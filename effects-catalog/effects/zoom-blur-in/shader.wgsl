struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // strength
    param1: f32, // blur_amount
    param2: f32, // curve
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let p = clamp(u.progress, 0.0, 1.0);
    let ramp = select(1.0 - p, p, u.is_outgoing > 0.5);
    let env = pow(clamp(ramp, 0.0, 1.0), max(u.param2, 0.4));
    let zoom = 1.0 + clamp(u.param0, 0.0, 2.0) * 0.65 * env;
    let center_uv = (clamped - vec2<f32>(0.5)) / zoom + vec2<f32>(0.5);
    let ray = (center_uv - vec2<f32>(0.5)) * (0.045 * clamp(u.param1, 0.0, 2.0) * env);

    var col = vec3<f32>(0.0);
    var alpha = 1.0;
    for (var i = 0; i < 6; i = i + 1) {
        let t = f32(i) / 5.0;
        let su = clamp(center_uv - ray * t, vec2<f32>(0.0), vec2<f32>(1.0));
        let s = textureSample(u_tex, u_sampler, su);
        col = col + s.rgb;
        if (i == 0) { alpha = s.a; }
    }
    return vec4<f32>(clamp(col / 6.0, vec3<f32>(0.0), vec3<f32>(1.0)), alpha);
}
