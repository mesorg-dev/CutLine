use std::collections::{BTreeMap, HashMap, HashSet};

use bytemuck::{Pod, Zeroable};
use cutline_core::{evaluate_clip_state, TimelineClip};

use crate::effects_store::InstalledEffect;

pub const FULLSCREEN_VS_WGSL: &str = r#"
struct VertexOut {
    @builtin(position) pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
};

@vertex
fn vs_main(@builtin(vertex_index) idx: u32) -> VertexOut {
    var positions = array<vec2<f32>, 3>(
        vec2<f32>(-1.0, -1.0),
        vec2<f32>(3.0, -1.0),
        vec2<f32>(-1.0, 3.0)
    );
    var uvs = array<vec2<f32>, 3>(
        vec2<f32>(0.0, 1.0),
        vec2<f32>(2.0, 1.0),
        vec2<f32>(0.0, -1.0)
    );
    var out: VertexOut;
    out.pos = vec4<f32>(positions[idx], 0.0, 1.0);
    out.uv = uvs[idx];
    return out;
}
"#;

const TRANSFORM_WGSL: &str = r#"
struct TransformUniforms {
    offset_x: f32,
    offset_y: f32,
    scale: f32,
    rotation_rad: f32,
    opacity: f32,
    src_aspect: f32,
    dst_aspect: f32,
    _pad: f32,
};

@group(0) @binding(0) var<uniform> t: TransformUniforms;
@group(0) @binding(1) var u_tex: texture_2d<f32>;
@group(0) @binding(2) var u_sampler: sampler;

@fragment
fn fs_main(@location(0) uv: vec2<f32>) -> @location(0) vec4<f32> {
    var p = uv - vec2<f32>(0.5, 0.5);
    p = p - vec2<f32>(t.offset_x, t.offset_y);
    p.x = p.x * t.dst_aspect;

    let c = cos(-t.rotation_rad);
    let s = sin(-t.rotation_rad);
    let rot = vec2<f32>(p.x * c - p.y * s, p.x * s + p.y * c);

    let inv_scale = 1.0 / max(t.scale, 0.01);
    var src_p = rot * inv_scale;
    src_p.x = src_p.x / max(t.src_aspect, 0.01);
    let src_uv = src_p + vec2<f32>(0.5, 0.5);

    if (src_uv.x < 0.0 || src_uv.x > 1.0 || src_uv.y < 0.0 || src_uv.y > 1.0) {
        return vec4<f32>(0.0, 0.0, 0.0, 1.0);
    }

    let col = textureSample(u_tex, u_sampler, src_uv);
    return vec4<f32>(col.rgb * t.opacity, col.a);
}
"#;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct TransformUniforms {
    offset_x: f32,
    offset_y: f32,
    scale: f32,
    rotation_rad: f32,
    opacity: f32,
    src_aspect: f32,
    dst_aspect: f32,
    _pad: f32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct EffectUniforms {
    pub time_sec: f32,
    pub duration_sec: f32,
    pub progress: f32,
    pub is_outgoing: f32,
    pub resolution: [f32; 2],
    pub params: [f32; 8],
    pub _pad: [f32; 2],
}

pub struct WgpuFrameRenderer {
    pub device: wgpu::Device,
    pub queue: wgpu::Queue,
    bind_group_layout: wgpu::BindGroupLayout,
    pipeline_layout: wgpu::PipelineLayout,
    sampler: wgpu::Sampler,
    transform_pipeline: wgpu::RenderPipeline,
    effect_pipelines: HashMap<String, wgpu::RenderPipeline>,
    failed_shaders: HashSet<String>,

    src_tex: Option<(u32, u32, wgpu::Texture, wgpu::TextureView)>,
    ping_tex: Option<(u32, u32, wgpu::Texture, wgpu::TextureView)>,
    pong_tex: Option<(u32, u32, wgpu::Texture, wgpu::TextureView)>,
    last_output_is_pong: bool,
}

impl WgpuFrameRenderer {
    pub fn new(device: wgpu::Device, queue: wgpu::Queue) -> Self {
        let bind_group_layout = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("cutline_fx_bgl"),
            entries: &[
                wgpu::BindGroupLayoutEntry {
                    binding: 0,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Buffer {
                        ty: wgpu::BufferBindingType::Uniform,
                        has_dynamic_offset: false,
                        min_binding_size: None,
                    },
                    count: None,
                },
                wgpu::BindGroupLayoutEntry {
                    binding: 1,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Texture {
                        sample_type: wgpu::TextureSampleType::Float { filterable: true },
                        view_dimension: wgpu::TextureViewDimension::D2,
                        multisampled: false,
                    },
                    count: None,
                },
                wgpu::BindGroupLayoutEntry {
                    binding: 2,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),
                    count: None,
                },
            ],
        });

        let pipeline_layout = device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
            label: Some("cutline_fx_layout"),
            bind_group_layouts: &[Some(&bind_group_layout)],
            immediate_size: 0,
        });

        let sampler = device.create_sampler(&wgpu::SamplerDescriptor {
            label: Some("cutline_linear_sampler"),
            mag_filter: wgpu::FilterMode::Linear,
            min_filter: wgpu::FilterMode::Linear,
            address_mode_u: wgpu::AddressMode::ClampToEdge,
            address_mode_v: wgpu::AddressMode::ClampToEdge,
            ..Default::default()
        });

        let transform_wgsl = format!("{FULLSCREEN_VS_WGSL}\n{TRANSFORM_WGSL}");
        let transform_pipeline =
            Self::compile_pipeline(&device, &pipeline_layout, "transform", &transform_wgsl)
                .expect("built-in transform shader must compile");

        Self {
            device,
            queue,
            bind_group_layout,
            pipeline_layout,
            sampler,
            transform_pipeline,
            effect_pipelines: HashMap::new(),
            failed_shaders: HashSet::new(),
            src_tex: None,
            ping_tex: None,
            pong_tex: None,
            last_output_is_pong: false,
        }
    }

    /// Creates a standalone offscreen wgpu renderer (used by background export).
    pub fn new_headless() -> Result<Self, String> {
        let mut inst_desc = wgpu::InstanceDescriptor::new_without_display_handle();
        inst_desc.backends = if cfg!(target_os = "windows") {
            wgpu::Backends::DX12
        } else {
            wgpu::Backends::DX12 | wgpu::Backends::VULKAN | wgpu::Backends::GL
        };
        let instance = wgpu::Instance::new(inst_desc);
        let adapter = pollster::block_on(instance.request_adapter(&wgpu::RequestAdapterOptions {
            power_preference: wgpu::PowerPreference::HighPerformance,
            compatible_surface: None,
            force_fallback_adapter: false,
            apply_limit_buckets: false,
        }))
        .map_err(|e| format!("Не найден GPU адаптер wgpu: {e}"))?;

        let adapter_limits = adapter.limits();
        let required_limits = if adapter_limits.max_texture_dimension_2d >= 2048 {
            wgpu::Limits::downlevel_defaults().using_resolution(adapter_limits)
        } else {
            wgpu::Limits::downlevel_webgl2_defaults()
        };

        let (device, queue) = pollster::block_on(adapter.request_device(&wgpu::DeviceDescriptor {
            label: Some("cutline_headless_export"),
            required_features: wgpu::Features::empty(),
            required_limits,
            memory_hints: wgpu::MemoryHints::Performance,
            ..Default::default()
        }))
        .map_err(|e| format!("Не удалось создать wgpu device: {e}"))?;

        Ok(Self::new(device, queue))
    }

    fn compile_pipeline(
        device: &wgpu::Device,
        layout: &wgpu::PipelineLayout,
        label: &str,
        wgsl: &str,
    ) -> Result<wgpu::RenderPipeline, String> {
        let scope = device.push_error_scope(wgpu::ErrorFilter::Validation);
        let module = device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: Some(label),
            source: wgpu::ShaderSource::Wgsl(wgsl.into()),
        });
        let pipeline = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some(label),
            layout: Some(layout),
            vertex: wgpu::VertexState {
                module: &module,
                entry_point: Some("vs_main"),
                buffers: &[],
                compilation_options: wgpu::PipelineCompilationOptions::default(),
            },
            fragment: Some(wgpu::FragmentState {
                module: &module,
                entry_point: Some("fs_main"),
                targets: &[Some(wgpu::ColorTargetState {
                    format: wgpu::TextureFormat::Rgba8Unorm,
                    blend: None,
                    write_mask: wgpu::ColorWrites::ALL,
                })],
                compilation_options: wgpu::PipelineCompilationOptions::default(),
            }),
            primitive: wgpu::PrimitiveState::default(),
            depth_stencil: None,
            multisample: wgpu::MultisampleState::default(),
            multiview_mask: None,
            cache: None,
        });
        if let Some(err) = pollster::block_on(scope.pop()) {
            return Err(format!("WGSL validation error ({label}): {err}"));
        }
        Ok(pipeline)
    }

    fn ensure_texture(
        device: &wgpu::Device,
        slot: &mut Option<(u32, u32, wgpu::Texture, wgpu::TextureView)>,
        w: u32,
        h: u32,
        label: &str,
        usage: wgpu::TextureUsages,
    ) {
        let needs_recreate = slot.as_ref().is_none_or(|(cw, ch, _, _)| *cw != w || *ch != h);
        if needs_recreate {
            let tex = device.create_texture(&wgpu::TextureDescriptor {
                label: Some(label),
                size: wgpu::Extent3d {
                    width: w,
                    height: h,
                    depth_or_array_layers: 1,
                },
                mip_level_count: 1,
                sample_count: 1,
                dimension: wgpu::TextureDimension::D2,
                format: wgpu::TextureFormat::Rgba8Unorm,
                usage,
                view_formats: &[],
            });
            let view = tex.create_view(&wgpu::TextureViewDescriptor::default());
            *slot = Some((w, h, tex, view));
        }
    }

    /// Renders a single clip frame through ClipTransform -> Effects -> Transition_in.
    /// Returns a reference to the final offscreen `wgpu::Texture` (`Rgba8Unorm`).
    #[allow(clippy::too_many_arguments)]
    pub fn render_clip_frame(
        &mut self,
        src_rgba: &[u8],
        src_w: u32,
        src_h: u32,
        out_w: u32,
        out_h: u32,
        clip: Option<&TimelineClip>,
        local_ms: u64,
        installed: &HashMap<String, InstalledEffect>,
    ) -> &wgpu::Texture {
        let src_w = src_w.max(1);
        let src_h = src_h.max(1);
        let out_w = out_w.max(1);
        let out_h = out_h.max(1);

        Self::ensure_texture(
            &self.device,
            &mut self.src_tex,
            src_w,
            src_h,
            "cutline_src",
            wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
        );
        Self::ensure_texture(
            &self.device,
            &mut self.ping_tex,
            out_w,
            out_h,
            "cutline_ping",
            wgpu::TextureUsages::RENDER_ATTACHMENT
                | wgpu::TextureUsages::TEXTURE_BINDING
                | wgpu::TextureUsages::COPY_SRC,
        );
        Self::ensure_texture(
            &self.device,
            &mut self.pong_tex,
            out_w,
            out_h,
            "cutline_pong",
            wgpu::TextureUsages::RENDER_ATTACHMENT
                | wgpu::TextureUsages::TEXTURE_BINDING
                | wgpu::TextureUsages::COPY_SRC,
        );

        // Upload source RGBA
        if let Some((_, _, tex, _)) = &self.src_tex {
            self.queue.write_texture(
                wgpu::TexelCopyTextureInfo {
                    texture: tex,
                    mip_level: 0,
                    origin: wgpu::Origin3d::ZERO,
                    aspect: wgpu::TextureAspect::All,
                },
                src_rgba,
                wgpu::TexelCopyBufferLayout {
                    offset: 0,
                    bytes_per_row: Some(4 * src_w),
                    rows_per_image: Some(src_h),
                },
                wgpu::Extent3d {
                    width: src_w,
                    height: src_h,
                    depth_or_array_layers: 1,
                },
            );
        }

        let evaluated = clip.map(|c| evaluate_clip_state(c, local_ms));
        let transform = evaluated
            .as_ref()
            .map(|e| e.transform)
            .unwrap_or_default();

        let t_uniform = TransformUniforms {
            offset_x: transform.offset_x,
            offset_y: transform.offset_y,
            scale: transform.scale,
            rotation_rad: transform.rotation_deg.to_radians(),
            opacity: transform.opacity,
            src_aspect: src_w as f32 / src_h as f32,
            dst_aspect: out_w as f32 / out_h as f32,
            _pad: 0.0,
        };

        // Pass 1: Transform (src -> ping)
        self.run_pass_src_to_ping(&t_uniform);
        self.last_output_is_pong = false;

        // Pass 2: Effects ping-pong
        if let Some(clip) = clip {
            let clip_dur_sec = (clip.timeline_duration_ms().max(1) as f32) / 1000.0;
            let time_sec = (local_ms as f32) / 1000.0;
            let progress = (time_sec / clip_dur_sec).clamp(0.0, 1.0);
            let animated_params = evaluated
                .as_ref()
                .map(|e| &e.effect_params)
                .cloned()
                .unwrap_or_default();

            for eff in &clip.effects {
                if !eff.enabled {
                    continue;
                }
                let Some(inst) = installed.get(&eff.effect_id) else {
                    continue;
                };
                let mut param_arr = [0.0_f32; 8];
                for (i, spec) in inst.manifest.params.iter().take(8).enumerate() {
                    let kf_key = cutline_core::effect_param_key(&eff.id, &spec.key);
                    param_arr[i] = animated_params
                        .get(&kf_key)
                        .copied()
                        .or_else(|| eff.params.get(&spec.key).copied())
                        .unwrap_or(spec.default);
                }

                let u = EffectUniforms {
                    time_sec,
                    duration_sec: clip_dur_sec,
                    progress,
                    is_outgoing: 0.0,
                    resolution: [out_w as f32, out_h as f32],
                    params: param_arr,
                    _pad: [0.0; 2],
                };
                self.run_effect_pass(&eff.effect_id, &inst.wgsl_source, &u);
            }

            // Pass 3: Incoming transition (transition_in)
            if let Some(tr) = &clip.transition_in {
                if local_ms < tr.duration_ms && tr.duration_ms > 0 {
                    if let Some(inst) = installed.get(&tr.transition_id) {
                        let mut param_arr = [0.0_f32; 8];
                        for (i, spec) in inst.manifest.params.iter().take(8).enumerate() {
                            param_arr[i] = tr.params.get(&spec.key).copied().unwrap_or(spec.default);
                        }
                        let dur_sec = (tr.duration_ms as f32) / 1000.0;
                        let u = EffectUniforms {
                            time_sec: (local_ms as f32) / 1000.0,
                            duration_sec: dur_sec,
                            progress: (local_ms as f32 / tr.duration_ms as f32).clamp(0.0, 1.0),
                            is_outgoing: 0.0,
                            resolution: [out_w as f32, out_h as f32],
                            params: param_arr,
                            _pad: [0.0; 2],
                        };
                        self.run_effect_pass(&tr.transition_id, &inst.wgsl_source, &u);
                    }
                }
            }
        }

        if self.last_output_is_pong {
            &self.pong_tex.as_ref().unwrap().2
        } else {
            &self.ping_tex.as_ref().unwrap().2
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn render_to_rgba(
        &mut self,
        src_rgba: &[u8],
        src_w: u32,
        src_h: u32,
        out_w: u32,
        out_h: u32,
        clip: Option<&TimelineClip>,
        local_ms: u64,
        installed: &HashMap<String, InstalledEffect>,
    ) -> Vec<u8> {
        let _ = self.render_clip_frame(
            src_rgba, src_w, src_h, out_w, out_h, clip, local_ms, installed,
        );
        let tex = if self.last_output_is_pong {
            &self.pong_tex.as_ref().unwrap().2
        } else {
            &self.ping_tex.as_ref().unwrap().2
        };

        let unpadded_row = out_w * 4;
        let align = wgpu::COPY_BYTES_PER_ROW_ALIGNMENT;
        let padded_row = unpadded_row.div_ceil(align) * align;
        let buf_size = (padded_row * out_h) as u64;

        let staging = self.device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("cutline_export_readback"),
            size: buf_size,
            usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
            mapped_at_creation: false,
        });

        let mut encoder = self
            .device
            .create_command_encoder(&wgpu::CommandEncoderDescriptor {
                label: Some("cutline_readback_enc"),
            });
        encoder.copy_texture_to_buffer(
            wgpu::TexelCopyTextureInfo {
                texture: tex,
                mip_level: 0,
                origin: wgpu::Origin3d::ZERO,
                aspect: wgpu::TextureAspect::All,
            },
            wgpu::TexelCopyBufferInfo {
                buffer: &staging,
                layout: wgpu::TexelCopyBufferLayout {
                    offset: 0,
                    bytes_per_row: Some(padded_row),
                    rows_per_image: Some(out_h),
                },
            },
            wgpu::Extent3d {
                width: out_w,
                height: out_h,
                depth_or_array_layers: 1,
            },
        );
        self.queue.submit(Some(encoder.finish()));

        let slice = staging.slice(..);
        let (tx, rx) = std::sync::mpsc::channel();
        slice.map_async(wgpu::MapMode::Read, move |res| {
            let _ = tx.send(res);
        });
        let _ = self.device.poll(wgpu::PollType::wait_indefinitely());
        let _ = rx.recv();

        let mapped = slice.get_mapped_range().expect("mapped readback buffer");
        let mut rgba = Vec::with_capacity((unpadded_row * out_h) as usize);
        for row in 0..out_h as usize {
            let start = row * padded_row as usize;
            rgba.extend_from_slice(&mapped[start..start + unpadded_row as usize]);
        }
        drop(mapped);
        staging.unmap();
        rgba
    }

    fn run_pass_src_to_ping(&self, uniform: &TransformUniforms) {
        let (_, _, _, src_view) = self.src_tex.as_ref().unwrap();
        let (_, _, _, ping_view) = self.ping_tex.as_ref().unwrap();

        let ubuf = self.device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("transform_ubuf"),
            size: std::mem::size_of::<TransformUniforms>() as u64,
            usage: wgpu::BufferUsages::UNIFORM | wgpu::BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });
        self.queue.write_buffer(&ubuf, 0, bytemuck::bytes_of(uniform));

        let bg = self.device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("transform_bg"),
            layout: &self.bind_group_layout,
            entries: &[
                wgpu::BindGroupEntry {
                    binding: 0,
                    resource: ubuf.as_entire_binding(),
                },
                wgpu::BindGroupEntry {
                    binding: 1,
                    resource: wgpu::BindingResource::TextureView(src_view),
                },
                wgpu::BindGroupEntry {
                    binding: 2,
                    resource: wgpu::BindingResource::Sampler(&self.sampler),
                },
            ],
        });

        let mut encoder = self
            .device
            .create_command_encoder(&wgpu::CommandEncoderDescriptor {
                label: Some("transform_enc"),
            });
        {
            let mut rpass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("transform_pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view: ping_view,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color::BLACK),
                        store: wgpu::StoreOp::Store,
                    },
                    depth_slice: None,
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            });
            rpass.set_pipeline(&self.transform_pipeline);
            rpass.set_bind_group(0, &bg, &[]);
            rpass.draw(0..3, 0..1);
        }
        self.queue.submit(Some(encoder.finish()));
    }

    fn run_effect_pass(&mut self, effect_id: &str, wgsl_source: &str, uniform: &EffectUniforms) {
        if self.failed_shaders.contains(effect_id) {
            return;
        }
        if !self.effect_pipelines.contains_key(effect_id) {
            let full_wgsl = format!("{FULLSCREEN_VS_WGSL}\n{wgsl_source}");
            match Self::compile_pipeline(
                &self.device,
                &self.pipeline_layout,
                effect_id,
                &full_wgsl,
            ) {
                Ok(pipeline) => {
                    self.effect_pipelines.insert(effect_id.to_string(), pipeline);
                }
                Err(err) => {
                    eprintln!("[cutline-desktop] {err} — pass-through");
                    self.failed_shaders.insert(effect_id.to_string());
                    return;
                }
            }
        }

        let pipeline = self.effect_pipelines.get(effect_id).unwrap();
        let (_, _, _, in_view) = if self.last_output_is_pong {
            self.pong_tex.as_ref().unwrap()
        } else {
            self.ping_tex.as_ref().unwrap()
        };
        let (_, _, _, out_view) = if self.last_output_is_pong {
            self.ping_tex.as_ref().unwrap()
        } else {
            self.pong_tex.as_ref().unwrap()
        };

        let ubuf = self.device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("fx_ubuf"),
            size: std::mem::size_of::<EffectUniforms>() as u64,
            usage: wgpu::BufferUsages::UNIFORM | wgpu::BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });
        self.queue.write_buffer(&ubuf, 0, bytemuck::bytes_of(uniform));

        let bg = self.device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("fx_bg"),
            layout: &self.bind_group_layout,
            entries: &[
                wgpu::BindGroupEntry {
                    binding: 0,
                    resource: ubuf.as_entire_binding(),
                },
                wgpu::BindGroupEntry {
                    binding: 1,
                    resource: wgpu::BindingResource::TextureView(in_view),
                },
                wgpu::BindGroupEntry {
                    binding: 2,
                    resource: wgpu::BindingResource::Sampler(&self.sampler),
                },
            ],
        });

        let mut encoder = self
            .device
            .create_command_encoder(&wgpu::CommandEncoderDescriptor {
                label: Some("fx_enc"),
            });
        {
            let mut rpass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("fx_pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view: out_view,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color::BLACK),
                        store: wgpu::StoreOp::Store,
                    },
                    depth_slice: None,
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            });
            rpass.set_pipeline(pipeline);
            rpass.set_bind_group(0, &bg, &[]);
            rpass.draw(0..3, 0..1);
        }
        self.queue.submit(Some(encoder.finish()));
        self.last_output_is_pong = !self.last_output_is_pong;
    }

    pub fn last_output_view(&self) -> Option<&wgpu::TextureView> {
        if self.last_output_is_pong {
            self.pong_tex.as_ref().map(|t| &t.3)
        } else {
            self.ping_tex.as_ref().map(|t| &t.3)
        }
    }
}

/// Validates a catalog `shader.wgsl` fragment shader combined with the fullscreen vertex shader.
pub fn validate_catalog_wgsl(wgsl_fragment: &str) -> Result<(), String> {
    let full = format!("{FULLSCREEN_VS_WGSL}\n{wgsl_fragment}");
    let module =
        naga::front::wgsl::parse_str(&full).map_err(|e| format!("WGSL parse error: {e:?}"))?;
    let mut validator = naga::valid::Validator::new(
        naga::valid::ValidationFlags::all(),
        naga::valid::Capabilities::all(),
    );
    validator
        .validate(&module)
        .map_err(|e| format!("WGSL validation error: {e:?}"))?;
    Ok(())
}

#[allow(dead_code)]
fn _unused_btreemap_marker(_: &BTreeMap<String, f32>) {}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::path::Path;

    #[test]
    fn all_catalog_wgsl_shaders_validate_with_naga() {
        let effects_dir = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("..")
            .join("..")
            .join("effects-catalog")
            .join("effects");

        let mut count = 0;
        for entry in fs::read_dir(&effects_dir).expect("read effects-catalog/effects") {
            let entry = entry.unwrap();
            let path = entry.path().join("shader.wgsl");
            if path.is_file() {
                let src = fs::read_to_string(&path)
                    .unwrap_or_else(|e| panic!("failed to read {}: {e}", path.display()));
                validate_catalog_wgsl(&src).unwrap_or_else(|e| {
                    panic!("shader {} failed naga validation: {e}", path.display())
                });
                count += 1;
            }
        }
        assert_eq!(count, 23, "expected all 23 catalog shaders to be validated");
    }
}
