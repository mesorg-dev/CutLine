struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // amplitude
    param1: f32, // frequency
    param2: f32, // curve
    param3: f32, // zoom_compensate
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
    let amp = clamp(u.param0, 0.0, 0.1) * env;
    let phase = u.time_sec * max(u.param1, 1.0);
    let jitter = vec2<f32>(sin(phase * 1.73 + 0.5), cos(phase * 2.31 + 1.1)) * amp;
    let margin_zoom = 1.0 + amp * 2.2 * clamp(u.param3, 0.0, 2.0);
    let sample_uv = (clamped - vec2<f32>(0.5)) / margin_zoom + vec2<f32>(0.5) + jitter;
    return textureSample(u_tex, u_sampler, clamp(sample_uv, vec2<f32>(0.0), vec2<f32>(1.0)));
}
