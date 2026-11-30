struct Uniforms {
    time_sec: f32,
    duration_sec: f32,
    progress: f32,
    is_outgoing: f32,
    resolution: vec2<f32>,
    param0: f32, // scanlines
    param1: f32, // chroma_shift
    param2: f32, // noise
    param3: f32, // vignette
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
    let shift = clamp(u.param1, 0.0, 0.05);
    let wobble = sin(clamped.y * 40.0 + u.time_sec * 9.0) * 0.0012;
    let base_uv = vec2<f32>(clamp(clamped.x + wobble, 0.0, 1.0), clamped.y);

    let r = textureSample(u_tex, u_sampler, clamp(base_uv + vec2<f32>(shift, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).r;
    let g_s = textureSample(u_tex, u_sampler, base_uv);
    let b = textureSample(u_tex, u_sampler, clamp(base_uv - vec2<f32>(shift, 0.0), vec2<f32>(0.0), vec2<f32>(1.0))).b;
    var col = vec3<f32>(r, g_s.g, b);

    let line = 0.5 + 0.5 * sin(clamped.y * max(u.resolution.y, 240.0) * 1.15);
    col = col * (1.0 - clamp(u.param0, 0.0, 0.9) * 0.45 * (1.0 - line));
    let grain = (hash12(clamped * 500.0 + vec2<f32>(u.time_sec * 37.0, u.time_sec * 19.0)) - 0.5) * clamp(u.param2, 0.0, 0.6);
    col = col + vec3<f32>(grain);
    let vig = 1.0 - smoothstep(0.35, 0.85, length(clamped - vec2<f32>(0.5))) * clamp(u.param3, 0.0, 1.0);
    col = col * vig;
    return vec4<f32>(clamp(col, vec3<f32>(0.0), vec3<f32>(1.0)), g_s.a);
}
