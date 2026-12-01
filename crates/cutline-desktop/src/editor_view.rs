use std::collections::HashMap;
use std::path::{Path, PathBuf};

use cutline_audio::BeatFocus;
use cutline_core::{
    add_clip_to_track, add_media_asset, add_segment, add_segment_to_timeline, delete_clip,
    frame_duration_ms, map_clip_timeline_to_source_ms, quantize_to_frame, set_asset_proxy_path,
    set_asset_waveform_peaks, split_clip, total_timeline_duration_ms, EffectKind, MediaKind,
    Project, ProjectHistory, TimelineClip, TrackKind,
};
use eframe::egui::{
    self, Align, Color32, ColorImage, CornerRadius, Key, Layout, RichText, Stroke, TextureHandle,
    TextureOptions, Vec2,
};
use eframe::egui_wgpu::RenderState;

use crate::audio_player::AudioPlaybackManager;
use crate::effects_store::EffectsStore;
use crate::export_dialog::ExportDialog;
use crate::inspector_pane::InspectorPane;
use crate::media::{DecodedFrame, FrameCache, MediaEvent, MediaJob, MediaWorker};
use crate::renderer::WgpuFrameRenderer;
use crate::storage::save_project_to_path;
use crate::theme::{
    ACCENT, BG_CANVAS, BORDER_SUBTLE, DANGER, SURFACE_CARD, SURFACE_PANEL, SURFACE_RAISED,
    TEXT_PRIMARY, TEXT_SECONDARY,
};
use crate::timeline_pane::TimelinePane;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum LeftTab {
    MediaAndSlicer,
    EffectsStore,
    Beats,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum StoreFilter {
    All,
    Effects,
    Transitions,
}

pub enum EditorAction {
    None,
    BackToProjects,
}

pub struct EditorView {
    pub project: Project,
    pub project_path: PathBuf,
    history: ProjectHistory,

    playhead_ms: u64,
    is_playing: bool,
    last_frame_instant: Option<std::time::Instant>,
    snap_enabled: bool,
    selected_clip_id: Option<String>,

    left_tab: LeftTab,
    store_filter: StoreFilter,
    selected_asset_id: Option<String>,
    slicer_in_ms: u64,
    slicer_out_ms: u64,
    slicer_name: String,

    beat_asset_id: Option<String>,
    beat_focus: BeatFocus,

    media_worker: MediaWorker,
    frame_cache: FrameCache,
    preview_texture: Option<TextureHandle>,
    wgpu_render_state: Option<RenderState>,
    wgpu_renderer: Option<WgpuFrameRenderer>,
    preview_wgpu_tex_id: Option<egui::TextureId>,
    last_requested_frame: Option<(String, u64)>,
    last_rendered_key: Option<(String, u64, String, u64, u64)>,
    asset_thumbnails: HashMap<String, Vec<TextureHandle>>,

    audio_player: AudioPlaybackManager,
    effects_store: EffectsStore,
    timeline_pane: TimelinePane,
    inspector_pane: InspectorPane,
    export_dialog: ExportDialog,

    status_notice: Option<String>,
}

impl EditorView {
    pub fn new(
        project: Project,
        project_path: PathBuf,
        ctx: egui::Context,
        wgpu_render_state: Option<RenderState>,
    ) -> Self {
        let selected_asset_id = project.assets.first().map(|a| a.id.clone());
        let beat_asset_id = project.beats.source_asset_id.clone();
        let wgpu_renderer = wgpu_render_state
            .as_ref()
            .map(|rs| WgpuFrameRenderer::new(rs.device.clone(), rs.queue.clone()));
        let export_dialog = ExportDialog::new(project.export_defaults);

        Self {
            project,
            project_path,
            history: ProjectHistory::new(),
            playhead_ms: 0,
            is_playing: false,
            last_frame_instant: None,
            snap_enabled: true,
            selected_clip_id: None,
            left_tab: LeftTab::MediaAndSlicer,
            store_filter: StoreFilter::All,
            selected_asset_id,
            slicer_in_ms: 0,
            slicer_out_ms: 2000,
            slicer_name: "Нарезка 1".to_string(),
            beat_asset_id,
            beat_focus: BeatFocus::Bass,
            media_worker: MediaWorker::new(ctx),
            frame_cache: FrameCache::new(64),
            preview_texture: None,
            wgpu_render_state,
            wgpu_renderer,
            preview_wgpu_tex_id: None,
            last_requested_frame: None,
            last_rendered_key: None,
            asset_thumbnails: HashMap::new(),
            audio_player: AudioPlaybackManager::new(),
            effects_store: EffectsStore::new(),
            timeline_pane: TimelinePane::new(),
            inspector_pane: InspectorPane::new(),
            export_dialog,
            status_notice: None,
        }
    }

    pub fn ui(&mut self, ui: &mut egui::Ui) -> EditorAction {
        let ctx = ui.ctx().clone();
        self.poll_background(&ctx);
        self.advance_playback(&ctx);
        self.handle_shortcuts(&ctx);

        let mut action = EditorAction::None;

        // Topbar
        egui::Panel::top("editor_topbar")
            .exact_size(48.0)
            .frame(
                egui::Frame::new()
                    .fill(SURFACE_PANEL)
                    .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                    .inner_margin(egui::Margin::symmetric(12, 8)),
            )
            .show(ui, |ui| {
                ui.horizontal_centered(|ui| {
                    if ui.button("← Проекты").clicked() {
                        self.audio_player.stop();
                        action = EditorAction::BackToProjects;
                    }
                    ui.separator();
                    ui.label(
                        RichText::new(&self.project.meta.name)
                            .strong()
                            .color(TEXT_PRIMARY),
                    );
                    ui.separator();

                    if ui
                        .add_enabled(self.history.can_undo(), egui::Button::new("↶ Undo"))
                        .clicked()
                    {
                        self.history.undo(&mut self.project);
                    }
                    if ui
                        .add_enabled(self.history.can_redo(), egui::Button::new("↷ Redo"))
                        .clicked()
                    {
                        self.history.redo(&mut self.project);
                    }

                    if ui.button("Сохранить").clicked() {
                        self.save_project();
                    }

                    let proxy_label = if self.project.meta.proxy.enabled {
                        "Прокси: Вкл"
                    } else {
                        "Прокси: Выкл"
                    };
                    ui.label(RichText::new(proxy_label).size(12.0).color(TEXT_SECONDARY));

                    if let Some(msg) = &self.status_notice {
                        ui.label(RichText::new(msg).size(12.0).color(ACCENT));
                    }

                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        let export_btn = egui::Button::new(
                            RichText::new("Экспорт").color(BG_CANVAS).strong(),
                        )
                        .fill(ACCENT)
                        .corner_radius(CornerRadius::same(6));
                        if ui.add(export_btn).clicked() {
                            self.export_dialog
                                .open_with_defaults(self.project.export_defaults);
                        }
                    });
                });
            });

        // FFmpeg missing banner
        if !self.media_worker.is_ffmpeg_available() {
            egui::Panel::top("ffmpeg_missing_banner")
                .frame(
                    egui::Frame::new()
                        .fill(Color32::from_rgb(0x2A, 0x1A, 0x1A))
                        .stroke(Stroke::new(1.0, DANGER))
                        .inner_margin(egui::Margin::symmetric(12, 6)),
                )
                .show(ui, |ui| {
                    ui.horizontal(|ui| {
                        ui.label(
                            RichText::new(
                                "FFmpeg / ffprobe не найдены (./ffmpeg/ или PATH). Превью видео и прокси недоступны.",
                            )
                            .color(TEXT_PRIMARY),
                        );
                        if ui.button("Указать папку FFmpeg").clicked() {
                            if let Some(dir) = rfd::FileDialog::new().pick_folder() {
                                if self.media_worker.set_ffmpeg_dir(&dir) {
                                    self.status_notice = Some("FFmpeg подключён".to_string());
                                } else {
                                    self.status_notice = Some(
                                        "В выбранной папке не найдены ffmpeg.exe и ffprobe.exe"
                                            .to_string(),
                                    );
                                }
                            }
                        }
                    });
                });
        }

        // Bottom TimelinePane
        egui::Panel::bottom("editor_timeline")
            .resizable(true)
            .default_size(250.0)
            .min_size(170.0)
            .frame(
                egui::Frame::new()
                    .fill(SURFACE_PANEL)
                    .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                    .inner_margin(egui::Margin::same(8)),
            )
            .show(ui, |ui| {
                self.timeline_pane.ui(
                    ui,
                    &mut self.project,
                    &mut self.history,
                    &mut self.playhead_ms,
                    &mut self.selected_clip_id,
                    self.snap_enabled,
                    &self.asset_thumbnails,
                    &self.effects_store,
                );
            });

        // Left Panel (Media & Slicer / Effects Store / Beats)
        egui::Panel::left("editor_left_panel")
            .resizable(true)
            .default_size(290.0)
            .min_size(230.0)
            .frame(
                egui::Frame::new()
                    .fill(SURFACE_PANEL)
                    .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                    .inner_margin(egui::Margin::same(10)),
            )
            .show(ui, |ui| {
                ui.horizontal_wrapped(|ui| {
                    ui.selectable_value(&mut self.left_tab, LeftTab::MediaAndSlicer, "Медиа");
                    ui.selectable_value(&mut self.left_tab, LeftTab::EffectsStore, "Эффекты");
                    ui.selectable_value(&mut self.left_tab, LeftTab::Beats, "Биты");
                });
                ui.separator();

                match self.left_tab {
                    LeftTab::MediaAndSlicer => self.media_and_slicer_ui(ui),
                    LeftTab::EffectsStore => self.effects_store_ui(ui, &ctx),
                    LeftTab::Beats => self.beats_ui(ui),
                }
            });

        // Right Panel (InspectorPane)
        egui::Panel::right("editor_right_panel")
            .resizable(true)
            .default_size(290.0)
            .min_size(230.0)
            .frame(
                egui::Frame::new()
                    .fill(SURFACE_PANEL)
                    .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                    .inner_margin(egui::Margin::same(10)),
            )
            .show(ui, |ui| {
                self.inspector_pane.ui(
                    ui,
                    &mut self.project,
                    &mut self.history,
                    self.selected_clip_id.as_deref(),
                    self.playhead_ms,
                    &self.effects_store,
                );
            });

        // Center-Top PreviewPane
        egui::CentralPanel::default()
            .frame(
                egui::Frame::new()
                    .fill(BG_CANVAS)
                    .inner_margin(egui::Margin::same(12)),
            )
            .show(ui, |ui| {
                self.preview_pane_ui(ui, &ctx);
            });

        self.export_dialog.ui(
            &ctx,
            &self.project,
            &self.media_worker.backend_snapshot(),
            &self.effects_store.installed,
        );

        action
    }

    fn media_and_slicer_ui(&mut self, ui: &mut egui::Ui) {
        if ui.button("+ Импорт медиа").clicked() {
            if let Some(files) = rfd::FileDialog::new()
                .add_filter(
                    "Медиафайлы",
                    &[
                        "mp4", "mov", "mkv", "avi", "webm", "mp3", "wav", "ogg", "flac", "aac",
                        "png", "jpg", "jpeg",
                    ],
                )
                .pick_files()
            {
                for path in files {
                    self.media_worker.submit(MediaJob::ProbeAndImport {
                        path,
                        proxy_config: self.project.meta.proxy,
                    });
                }
                self.status_notice = Some("Импорт медиа...".to_string());
            }
        }

        ui.add_space(6.0);
        egui::ScrollArea::vertical()
            .max_height(210.0)
            .show(ui, |ui| {
                if self.project.assets.is_empty() {
                    ui.label(RichText::new("Нет импортированных файлов").color(TEXT_SECONDARY));
                }
                let assets = self.project.assets.clone();
                for asset in assets {
                    let selected = self.selected_asset_id.as_deref() == Some(asset.id.as_str());
                    egui::Frame::new()
                        .fill(if selected { SURFACE_RAISED } else { SURFACE_CARD })
                        .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                        .corner_radius(CornerRadius::same(6))
                        .inner_margin(egui::Margin::same(8))
                        .show(ui, |ui| {
                            ui.horizontal(|ui| {
                                if ui
                                    .selectable_label(selected, &asset.display_name)
                                    .clicked()
                                {
                                    self.selected_asset_id = Some(asset.id.clone());
                                    self.slicer_in_ms = 0;
                                    self.slicer_out_ms = asset.duration_ms.min(3000);
                                }
                                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                                    if ui.small_button("+ На таймлайн").clicked() {
                                        let target_kind = match asset.kind {
                                            MediaKind::Video => TrackKind::Video,
                                            MediaKind::Audio => TrackKind::Audio,
                                        };
                                        if let Some(track) =
                                            self.project.tracks.iter().find(|t| t.kind == target_kind)
                                        {
                                            let tid = track.id.clone();
                                            self.history.push_snapshot(self.project.clone());
                                            if let Ok(cid) = add_clip_to_track(
                                                &mut self.project,
                                                &tid,
                                                &asset.id,
                                                None,
                                                0,
                                                asset.duration_ms,
                                                1.0,
                                            ) {
                                                self.selected_clip_id = Some(cid);
                                            }
                                        }
                                    }
                                });
                            });
                            let proxy_tag = if asset.proxy_path.is_some() {
                                " · Proxy"
                            } else {
                                ""
                            };
                            ui.label(
                                RichText::new(format!("{:.1} с{proxy_tag}", asset.duration_ms as f32 / 1000.0))
                                    .size(11.0)
                                    .color(TEXT_SECONDARY),
                            );
                        });
                    ui.add_space(4.0);
                }
            });

        ui.separator();
        ui.label(RichText::new("Нарезка (Slicer)").strong().color(TEXT_PRIMARY));
        if let Some(asset) = self
            .selected_asset_id
            .as_deref()
            .and_then(|id| self.project.assets.iter().find(|a| a.id == id))
            .cloned()
        {
            let max_ms = asset.duration_ms.max(100);
            self.slicer_in_ms = self.slicer_in_ms.min(max_ms.saturating_sub(100));
            self.slicer_out_ms = self.slicer_out_ms.clamp(self.slicer_in_ms + 100, max_ms);

            ui.horizontal(|ui| {
                ui.label("In (I):");
                let mut in_f = self.slicer_in_ms as f64;
                if ui
                    .add(egui::DragValue::new(&mut in_f).range(0.0..=(max_ms - 100) as f64).speed(50.0))
                    .changed()
                {
                    self.slicer_in_ms = in_f.round() as u64;
                }
                ui.label("Out (O):");
                let mut out_f = self.slicer_out_ms as f64;
                if ui
                    .add(
                        egui::DragValue::new(&mut out_f)
                            .range((self.slicer_in_ms + 100) as f64..=max_ms as f64)
                            .speed(50.0),
                    )
                    .changed()
                {
                    self.slicer_out_ms = out_f.round() as u64;
                }
            });
            ui.horizontal(|ui| {
                ui.add(egui::TextEdit::singleline(&mut self.slicer_name).desired_width(130.0));
                if ui.button("Создать нарезку").clicked() {
                    self.history.push_snapshot(self.project.clone());
                    if add_segment(
                        &mut self.project,
                        &asset.id,
                        &self.slicer_name,
                        self.slicer_in_ms,
                        self.slicer_out_ms,
                    )
                    .is_ok()
                    {
                        self.slicer_name = format!("Нарезка {}", self.project.segments.len() + 1);
                    }
                }
            });
        } else {
            ui.label(RichText::new("Выберите ассет выше").color(TEXT_SECONDARY));
        }

        ui.add_space(4.0);
        let segments = self.project.segments.clone();
        egui::ScrollArea::vertical().show(ui, |ui| {
            for seg in segments {
                ui.horizontal(|ui| {
                    ui.label(
                        RichText::new(format!(
                            "{} ({:.1}–{:.1}с)",
                            seg.name,
                            seg.source_in_ms as f32 / 1000.0,
                            seg.source_out_ms as f32 / 1000.0
                        ))
                        .size(12.0),
                    );
                    if ui.small_button("Вставить").clicked() {
                        if let Some(asset) =
                            self.project.assets.iter().find(|a| a.id == seg.asset_id)
                        {
                            let kind = match asset.kind {
                                MediaKind::Video => TrackKind::Video,
                                MediaKind::Audio => TrackKind::Audio,
                            };
                            if let Some(track) = self.project.tracks.iter().find(|t| t.kind == kind)
                            {
                                let tid = track.id.clone();
                                self.history.push_snapshot(self.project.clone());
                                let _ = add_segment_to_timeline(
                                    &mut self.project,
                                    &seg.id,
                                    &tid,
                                    self.playhead_ms,
                                );
                            }
                        }
                    }
                });
            }
        });
    }

    fn effects_store_ui(&mut self, ui: &mut egui::Ui, ctx: &egui::Context) {
        ui.horizontal(|ui| {
            if ui
                .add_enabled(
                    !self.effects_store.loading_catalog,
                    egui::Button::new("Обновить каталог"),
                )
                .clicked()
            {
                self.effects_store.fetch_catalog(ctx);
            }
            if self.effects_store.loading_catalog {
                ui.spinner();
            }
        });

        ui.horizontal(|ui| {
            ui.selectable_value(&mut self.store_filter, StoreFilter::All, "Все");
            ui.selectable_value(&mut self.store_filter, StoreFilter::Effects, "Эффекты");
            ui.selectable_value(&mut self.store_filter, StoreFilter::Transitions, "Переходы");
        });

        if let Some(msg) = &self.effects_store.status_message {
            ui.label(RichText::new(msg).color(DANGER).size(12.0));
        }

        ui.separator();
        egui::ScrollArea::vertical().show(ui, |ui| {
            let Some(catalog) = self.effects_store.catalog.clone() else {
                ui.label(
                    RichText::new("Нажмите «Обновить каталог» для загрузки из GitHub.")
                        .color(TEXT_SECONDARY),
                );
                return;
            };

            for pkg in catalog.packages {
                let matches_filter = match self.store_filter {
                    StoreFilter::All => true,
                    StoreFilter::Effects => pkg.kind == EffectKind::Effect,
                    StoreFilter::Transitions => pkg.kind == EffectKind::Transition,
                };
                if !matches_filter {
                    continue;
                }

                let is_installed = self.effects_store.installed.contains_key(&pkg.id);
                let is_downloading = self.effects_store.downloading_id.as_deref() == Some(&pkg.id);

                egui::Frame::new()
                    .fill(SURFACE_CARD)
                    .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                    .corner_radius(CornerRadius::same(6))
                    .inner_margin(egui::Margin::same(8))
                    .show(ui, |ui| {
                        ui.horizontal(|ui| {
                            ui.label(RichText::new(&pkg.name).strong());
                            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                                if is_installed {
                                    if ui.small_button(RichText::new("Удалить").color(DANGER)).clicked() {
                                        self.effects_store.uninstall_package(&pkg.id);
                                    }
                                } else if is_downloading {
                                    ui.spinner();
                                } else if ui.small_button("Скачать").clicked() {
                                    self.effects_store.download_package(&pkg, ctx);
                                }
                            });
                        });
                        ui.label(
                            RichText::new(&pkg.description)
                                .size(11.0)
                                .color(TEXT_SECONDARY),
                        );
                    });
                ui.add_space(4.0);
            }
        });
    }

    fn beats_ui(&mut self, ui: &mut egui::Ui) {
        ui.label(RichText::new("Анализ битов").strong());
        let assets = self.project.assets.clone();
        let current_name = self
            .beat_asset_id
            .as_deref()
            .and_then(|id| assets.iter().find(|a| a.id == id))
            .map(|a| a.display_name.as_str())
            .unwrap_or("Выбрать трек...");

        egui::ComboBox::from_id_salt("beat_asset_combo")
            .selected_text(current_name)
            .show_ui(ui, |ui| {
                for asset in &assets {
                    ui.selectable_value(
                        &mut self.beat_asset_id,
                        Some(asset.id.clone()),
                        &asset.display_name,
                    );
                }
            });

        ui.horizontal(|ui| {
            ui.label("Режим:");
            ui.selectable_value(&mut self.beat_focus, BeatFocus::Bass, "Бас");
            ui.selectable_value(&mut self.beat_focus, BeatFocus::All, "Весь спектр");
        });

        if ui.button("Анализировать биты").clicked() {
            if let Some(asset_id) = &self.beat_asset_id {
                if let Some(asset) = assets.iter().find(|a| &a.id == asset_id) {
                    self.media_worker.submit(MediaJob::AnalyzeAudio {
                        asset_id: asset.id.clone(),
                        path: PathBuf::from(&asset.source_path),
                        focus: self.beat_focus,
                    });
                    self.status_notice = Some("Анализ битов...".to_string());
                }
            }
        }

        ui.separator();
        if let Some(bpm) = self.project.beats.estimated_bpm {
            ui.label(RichText::new(format!("BPM: {bpm:.1}")).size(16.0).strong());
        } else {
            ui.label(RichText::new("BPM: —").color(TEXT_SECONDARY));
        }

        ui.add(
            egui::Slider::new(&mut self.project.beats.sensitivity, 0.05..=1.0)
                .text("Чувствительность"),
        );
        let mut min_iv = self.project.beats.min_interval_ms as f32;
        if ui
            .add(egui::Slider::new(&mut min_iv, 60.0..=800.0).text("Мин. интервал (мс)"))
            .changed()
        {
            self.project.beats.min_interval_ms = min_iv.round() as u64;
        }
        ui.label(
            RichText::new(format!(
                "Активных битов: {}",
                self.project.beats.active_beats().len()
            ))
            .size(12.0)
            .color(TEXT_SECONDARY),
        );
    }

    fn preview_pane_ui(&mut self, ui: &mut egui::Ui, ctx: &egui::Context) {
        let transport_height = 42.0;
        let avail = ui.available_size();
        let canvas_avail = Vec2::new(avail.x, (avail.y - transport_height - 8.0).max(100.0));

        let proj_w = self.project.meta.resolution.width.max(1) as f32;
        let proj_h = self.project.meta.resolution.height.max(1) as f32;
        let aspect = proj_w / proj_h;

        let mut draw_size = Vec2::new(canvas_avail.x, canvas_avail.x / aspect);
        if draw_size.y > canvas_avail.y {
            draw_size = Vec2::new(canvas_avail.y * aspect, canvas_avail.y);
        }

        // Request frame for active video clip at playhead_ms
        self.request_active_preview_frame(ctx);

        let (canvas_outer, _) = ui.allocate_exact_size(canvas_avail, egui::Sense::hover());
        let preview_rect = egui::Rect::from_center_size(canvas_outer.center(), draw_size);
        let painter = ui.painter_at(canvas_outer);
        painter.rect_filled(preview_rect, 4.0, Color32::BLACK);

        if let Some(tex_id) = self.preview_wgpu_tex_id {
            painter.image(
                tex_id,
                preview_rect,
                egui::Rect::from_min_max(egui::Pos2::ZERO, egui::Pos2::new(1.0, 1.0)),
                Color32::WHITE,
            );
        } else if let Some(tex) = &self.preview_texture {
            painter.image(
                tex.id(),
                preview_rect,
                egui::Rect::from_min_max(egui::Pos2::ZERO, egui::Pos2::new(1.0, 1.0)),
                Color32::WHITE,
            );
        } else {
            painter.text(
                preview_rect.center(),
                egui::Align2::CENTER_CENTER,
                format!(
                    "{}×{}",
                    self.project.meta.resolution.width, self.project.meta.resolution.height
                ),
                egui::FontId::proportional(14.0),
                TEXT_SECONDARY,
            );
        }
        painter.rect_stroke(
            preview_rect,
            4.0,
            Stroke::new(1.0, BORDER_SUBTLE),
            egui::StrokeKind::Inside,
        );

        // Transport bar
        ui.add_space(6.0);
        ui.horizontal(|ui| {
            let tc = format_timecode(self.playhead_ms, self.project.meta.fps);
            ui.label(RichText::new(tc).monospace().strong().color(TEXT_PRIMARY));
            ui.separator();

            let frame_ms = frame_duration_ms(self.project.meta.fps);
            if ui.button("< 1к").clicked() {
                self.pause_playback();
                self.playhead_ms = self.playhead_ms.saturating_sub(frame_ms);
            }
            if ui
                .button(if self.is_playing { "Пауза" } else { "Play" })
                .clicked()
            {
                self.toggle_playback();
            }
            if ui.button("1к >").clicked() {
                self.pause_playback();
                self.playhead_ms = self.playhead_ms.saturating_add(frame_ms);
            }

            ui.separator();
            ui.checkbox(&mut self.snap_enabled, "Snap");
        });
    }

    fn request_active_preview_frame(&mut self, ctx: &egui::Context) {
        let mut found: Option<(TimelineClip, String, u64)> = None;
        for track in &self.project.tracks {
            if track.kind != TrackKind::Video || track.muted {
                continue;
            }
            for clip in &track.clips {
                if self.playhead_ms >= clip.timeline_start_ms
                    && self.playhead_ms < clip.timeline_end_ms()
                {
                    if let Some(asset) = self.project.assets.iter().find(|a| a.id == clip.asset_id)
                    {
                        let local_ms = self.playhead_ms - clip.timeline_start_ms;
                        let source_ms = map_clip_timeline_to_source_ms(
                            &self.project,
                            &clip.id,
                            local_ms,
                        )
                        .unwrap_or(clip.source_in_ms);
                        let path = if self.project.meta.proxy.enabled {
                            asset
                                .proxy_path
                                .as_deref()
                                .unwrap_or(&asset.source_path)
                                .to_string()
                        } else {
                            asset.source_path.clone()
                        };
                        found = Some((
                            clip.clone(),
                            path,
                            quantize_to_frame(source_ms, self.project.meta.fps),
                        ));
                        break;
                    }
                }
            }
            if found.is_some() {
                break;
            }
        }

        let Some((clip, path, bucket_ms)) = found else {
            self.preview_wgpu_tex_id = None;
            self.last_rendered_key = None;
            return;
        };

        let local_ms = self.playhead_ms.saturating_sub(clip.timeline_start_ms);
        let render_key = (
            path.clone(),
            bucket_ms,
            clip.id.clone(),
            self.project.meta.updated_at_ms,
            if clip.keyframes.is_empty() && clip.transition_in.is_none() {
                0
            } else {
                quantize_to_frame(local_ms, self.project.meta.fps)
            },
        );

        if self.last_rendered_key.as_ref() == Some(&render_key)
            && (self.preview_wgpu_tex_id.is_some() || self.preview_texture.is_some())
        {
            return;
        }

        if let Some(frame) = self.frame_cache.get(&path, bucket_ms) {
            self.render_frame_to_preview(ctx, &frame, Some(&clip), local_ms);
            self.last_rendered_key = Some(render_key);
            return;
        }

        if self.last_requested_frame.as_ref() != Some(&(path.clone(), bucket_ms)) {
            self.last_requested_frame = Some((path.clone(), bucket_ms));
            self.media_worker.request_preview_frame(
                PathBuf::from(path),
                bucket_ms,
                960,
                960,
            );
        }
    }

    fn render_frame_to_preview(
        &mut self,
        ctx: &egui::Context,
        frame: &DecodedFrame,
        clip: Option<&TimelineClip>,
        local_ms: u64,
    ) {
        if let (Some(renderer), Some(rs)) = (&mut self.wgpu_renderer, &self.wgpu_render_state) {
            let proj_w = self.project.meta.resolution.width.clamp(16, 1280);
            let proj_h = self.project.meta.resolution.height.clamp(16, 1280);
            let _ = renderer.render_clip_frame(
                &frame.rgba,
                frame.width,
                frame.height,
                proj_w,
                proj_h,
                clip,
                local_ms,
                &self.effects_store.installed,
            );
            if let Some(view) = renderer.last_output_view() {
                let mut egui_renderer = rs.renderer.write();
                match self.preview_wgpu_tex_id {
                    Some(id) => {
                        egui_renderer.update_egui_texture_from_wgpu_texture(
                            &rs.device,
                            view,
                            wgpu::FilterMode::Linear,
                            id,
                        );
                    }
                    None => {
                        let id = egui_renderer.register_native_texture(
                            &rs.device,
                            view,
                            wgpu::FilterMode::Linear,
                        );
                        self.preview_wgpu_tex_id = Some(id);
                    }
                }
                return;
            }
        }

        let img = ColorImage::from_rgba_unmultiplied(
            [frame.width as usize, frame.height as usize],
            &frame.rgba,
        );
        self.preview_texture =
            Some(ctx.load_texture("preview_frame", img, TextureOptions::LINEAR));
    }

    fn poll_background(&mut self, ctx: &egui::Context) {
        self.effects_store.poll();
        for ev in self.media_worker.poll_events() {
            match ev {
                MediaEvent::ImportedAsset {
                    path,
                    probe,
                    proxy_path,
                    waveform_peaks,
                } => {
                    let kind = if probe.width.is_some() {
                        MediaKind::Video
                    } else {
                        MediaKind::Audio
                    };
                    let display_name = path
                        .file_name()
                        .and_then(|n| n.to_str())
                        .unwrap_or("media")
                        .to_string();
                    let asset_id = add_media_asset(
                        &mut self.project,
                        kind,
                        display_name,
                        path.to_string_lossy().to_string(),
                        probe.duration_ms,
                        probe.width,
                        probe.height,
                        probe.fps,
                        waveform_peaks,
                    );
                    if let Some(proxy) = proxy_path {
                        let _ = set_asset_proxy_path(
                            &mut self.project,
                            &asset_id,
                            Some(proxy.to_string_lossy().to_string()),
                        );
                    }
                    if self.selected_asset_id.is_none() {
                        self.selected_asset_id = Some(asset_id.clone());
                    }
                    if kind == MediaKind::Video && !probe.is_still_image {
                        self.media_worker.submit(MediaJob::GenerateThumbnails {
                            asset_id,
                            path,
                            duration_ms: probe.duration_ms,
                        });
                    }
                    self.status_notice = Some("Медиа импортировано".to_string());
                }
                MediaEvent::ImportFailed { path, error } => {
                    self.status_notice = Some(format!(
                        "Ошибка импорта {}: {error}",
                        path.file_name().and_then(|n| n.to_str()).unwrap_or("")
                    ));
                }
                MediaEvent::PreviewFrameReady {
                    path,
                    bucket_ms,
                    frame,
                } => {
                    self.frame_cache.insert(path, bucket_ms, frame);
                }
                MediaEvent::ThumbnailsReady { asset_id, frames } => {
                    let mut textures = Vec::with_capacity(frames.len());
                    for (idx, frame) in frames.into_iter().enumerate() {
                        let img = ColorImage::from_rgba_unmultiplied(
                            [frame.width as usize, frame.height as usize],
                            &frame.rgba,
                        );
                        textures.push(ctx.load_texture(
                            format!("thumb_{asset_id}_{idx}"),
                            img,
                            TextureOptions::LINEAR,
                        ));
                    }
                    self.asset_thumbnails.insert(asset_id, textures);
                }
                MediaEvent::AudioAnalyzed { asset_id, analysis } => {
                    let _ = set_asset_waveform_peaks(
                        &mut self.project,
                        &asset_id,
                        analysis.waveform_peaks,
                    );
                    self.project.beats.source_asset_id = Some(asset_id);
                    self.project.beats.estimated_bpm = analysis.estimated_bpm;
                    self.project.beats.raw_beats = analysis.raw_beats;
                    self.status_notice = Some("Биты проанализированы".to_string());
                }
                MediaEvent::AudioAnalysisFailed { error } => {
                    self.status_notice = Some(error);
                }
            }
        }
    }

    fn toggle_playback(&mut self) {
        if self.is_playing {
            self.pause_playback();
        } else {
            self.is_playing = true;
            self.last_frame_instant = Some(std::time::Instant::now());
            self.audio_player
                .start_playback(&self.project, self.playhead_ms);
        }
    }

    fn pause_playback(&mut self) {
        self.is_playing = false;
        self.last_frame_instant = None;
        self.audio_player.stop();
    }

    fn advance_playback(&mut self, ctx: &egui::Context) {
        if !self.is_playing {
            return;
        }
        let now = std::time::Instant::now();
        if let Some(prev) = self.last_frame_instant {
            let dt_ms = now.duration_since(prev).as_millis() as u64;
            self.playhead_ms = self.playhead_ms.saturating_add(dt_ms);
            let total = total_timeline_duration_ms(&self.project);
            if total > 0 && self.playhead_ms >= total {
                self.playhead_ms = total;
                self.pause_playback();
            }
        }
        self.last_frame_instant = Some(now);
        ctx.request_repaint_after(std::time::Duration::from_millis(16));
    }

    fn handle_shortcuts(&mut self, ctx: &egui::Context) {
        if ctx.egui_wants_keyboard_input() {
            return;
        }
        let frame_ms = frame_duration_ms(self.project.meta.fps);

        let (
            space,
            left,
            right,
            shift,
            ctrl,
            key_s,
            key_k,
            key_z,
            key_y,
            key_del,
            key_i,
            key_o,
        ) = ctx.input(|i| {
            (
                i.key_pressed(Key::Space),
                i.key_pressed(Key::ArrowLeft),
                i.key_pressed(Key::ArrowRight),
                i.modifiers.shift,
                i.modifiers.ctrl,
                i.key_pressed(Key::S),
                i.key_pressed(Key::K),
                i.key_pressed(Key::Z),
                i.key_pressed(Key::Y),
                i.key_pressed(Key::Delete),
                i.key_pressed(Key::I),
                i.key_pressed(Key::O),
            )
        });

        if space {
            self.toggle_playback();
        }
        if left {
            self.pause_playback();
            let step = if shift { frame_ms * 10 } else { frame_ms };
            self.playhead_ms = self.playhead_ms.saturating_sub(step);
        }
        if right {
            self.pause_playback();
            let step = if shift { frame_ms * 10 } else { frame_ms };
            self.playhead_ms = self.playhead_ms.saturating_add(step);
        }
        if ctrl && key_s {
            self.save_project();
        } else if (key_s && !ctrl) || (ctrl && key_k) {
            self.split_at_playhead();
        }
        if ctrl && key_z {
            self.history.undo(&mut self.project);
        }
        if ctrl && key_y {
            self.history.redo(&mut self.project);
        }
        if key_del {
            if let Some(cid) = self.selected_clip_id.take() {
                self.history.push_snapshot(self.project.clone());
                let _ = delete_clip(&mut self.project, &cid);
            }
        }
        if key_i {
            self.slicer_in_ms = self.playhead_ms;
        }
        if key_o {
            self.slicer_out_ms = self.playhead_ms.max(self.slicer_in_ms + 100);
        }
    }

    fn split_at_playhead(&mut self) {
        let target_clip_id = self
            .selected_clip_id
            .clone()
            .filter(|cid| {
                self.project.tracks.iter().any(|t| {
                    t.clips.iter().any(|c| {
                        &c.id == cid
                            && self.playhead_ms > c.timeline_start_ms
                            && self.playhead_ms < c.timeline_end_ms()
                    })
                })
            })
            .or_else(|| {
                self.project.tracks.iter().find_map(|t| {
                    t.clips
                        .iter()
                        .find(|c| {
                            self.playhead_ms > c.timeline_start_ms
                                && self.playhead_ms < c.timeline_end_ms()
                        })
                        .map(|c| c.id.clone())
                })
            });

        if let Some(cid) = target_clip_id {
            if let Some(clip) = self
                .project
                .tracks
                .iter()
                .flat_map(|t| t.clips.iter())
                .find(|c| c.id == cid)
            {
                let offset = self.playhead_ms - clip.timeline_start_ms;
                self.history.push_snapshot(self.project.clone());
                if let Ok((_, right_id)) = split_clip(&mut self.project, &cid, offset) {
                    self.selected_clip_id = Some(right_id);
                }
            }
        }
    }

    fn save_project(&mut self) {
        match save_project_to_path(&self.project, &self.project_path) {
            Ok(()) => self.status_notice = Some("Сохранено".to_string()),
            Err(err) => self.status_notice = Some(err),
        }
    }
}

pub fn format_timecode(ms: u64, fps: u32) -> String {
    let total_secs = ms / 1000;
    let mins = total_secs / 60;
    let secs = total_secs % 60;
    let rem_ms = ms % 1000;
    let frame = ((rem_ms as f64 * fps.max(1) as f64) / 1000.0).floor() as u32;
    format!("{mins:02}:{secs:02}.{frame:02}")
}

#[allow(dead_code)]
fn _path_exists(p: &Path) -> bool {
    p.exists()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn format_timecode_formats_minutes_seconds_and_frames() {
        assert_eq!(format_timecode(0, 30), "00:00.00");
        assert_eq!(format_timecode(65_500, 30), "01:05.15");
    }
}
