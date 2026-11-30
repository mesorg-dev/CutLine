struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // softness
    param1: f32, // invert
    param2: f32, // curve
};

@group(0) @binding(0) var<uniform> u: Uniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    let clamped = clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
    let src = textureSample(u_tex, u_sampler, clamped);
    let aspect = max(u.resolution.x, 1.0) / max(u.resolution.y, 1.0);
    let d = (clamped - vec2<f32>(0.5)) * vec2<f32>(aspect, 1.0);
    let max_r = length(vec2<f32>(aspect * 0.5, 0.5)) + 0.05;
    let dist = length(d) / max_r;

    let p = clamp(u.progress, 0.0, 1.0);
    let vis = select(p, 1.0 - p, u.is_outgoing > 0.5);
    let radius = pow(clamp(vis, 0.0, 1.0), max(u.param2, 0.4));
    let soft = clamp(u.param0, 0.005, 0.4);
    var mask = 1.0 - smoothstep(radius - soft, radius + soft, dist);
    if (u.param1 >= 0.5) {
        mask = 1.0 - mask;
    }
    return vec4<f32>(src.rgb * mask, src.a);
}
