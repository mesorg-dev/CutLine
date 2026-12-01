use std::collections::{BTreeMap, HashMap};

use cutline_core::{
    add_track, clear_clip_transition_in, move_clip, set_clip_transition_in, toggle_track_mute,
    total_timeline_duration_ms, trim_clip, Project, ProjectHistory, TrackKind, TrimEdge,
    MIN_TRANSITION_DURATION_MS,
};
use eframe::egui::{
    self, Align2, Color32, CornerRadius, CursorIcon, FontId, Painter, Pos2, Rect, Sense, Stroke,
    TextureHandle, Vec2,
};

use crate::effects_store::EffectsStore;
use crate::theme::{
    ACCENT, BG_CANVAS, BORDER_SUBTLE, SURFACE_CARD, SURFACE_PANEL, SURFACE_RAISED, TEXT_PRIMARY,
    TEXT_SECONDARY,
};

const HEADER_WIDTH: f32 = 148.0;
const RULER_HEIGHT: f32 = 28.0;
const TRACK_HEIGHT: f32 = 64.0;
const TRACK_GAP: f32 = 6.0;
const TRIM_HANDLE_PX: f32 = 7.0;

#[derive(Debug, Clone)]
enum DragMode {
    None,
    ScrubRuler,
    MoveClip {
        clip_id: String,
        track_id: String,
        grab_offset_ms: i64,
    },
    TrimClip {
        clip_id: String,
        edge: TrimEdge,
    },
}

pub struct TimelinePane {
    pub px_per_sec: f32,
    pub scroll_x_px: f32,
    drag_mode: DragMode,
    transition_popup_clip_id: Option<String>,
    pub last_snap_ms: Option<u64>,
    cached_beats_key: (usize, u32, u64),
    cached_beats: Vec<cutline_audio::BeatMarker>,
}

impl TimelinePane {
    pub fn new() -> Self {
        Self {
            px_per_sec: 80.0,
            scroll_x_px: 0.0,
            drag_mode: DragMode::None,
            transition_popup_clip_id: None,
            last_snap_ms: None,
            cached_beats_key: (0, 0, 0),
            cached_beats: Vec::new(),
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn ui(
        &mut self,
        ui: &mut egui::Ui,
        project: &mut Project,
        history: &mut ProjectHistory,
        playhead_ms: &mut u64,
        selected_clip_id: &mut Option<String>,
        snap_enabled: bool,
        thumbnails: &HashMap<String, Vec<TextureHandle>>,
        effects_store: &EffectsStore,
    ) {
        let total_ms = total_timeline_duration_ms(project).max(10_000);
        let snap_threshold_ms = if snap_enabled { 60 } else { 0 };

        // Toolbar row above timeline
        ui.horizontal(|ui| {
            if ui.small_button("+ Видео").clicked() {
                history.push_snapshot(project.clone());
                add_track(project, TrackKind::Video);
            }
            if ui.small_button("+ Аудио").clicked() {
                history.push_snapshot(project.clone());
                add_track(project, TrackKind::Audio);
            }
            ui.separator();
            ui.label(egui::RichText::new("Зум:").color(TEXT_SECONDARY).size(12.0));
            if ui.small_button("−").clicked() {
                self.px_per_sec = (self.px_per_sec / 1.25).clamp(15.0, 400.0);
            }
            if ui.small_button("+").clicked() {
                self.px_per_sec = (self.px_per_sec * 1.25).clamp(15.0, 400.0);
            }
            ui.label(
                egui::RichText::new(format!("{:.0} px/с", self.px_per_sec))
                    .color(TEXT_SECONDARY)
                    .size(11.0),
            );
            if let Some(snap_ms) = self.last_snap_ms {
                ui.separator();
                ui.label(
                    egui::RichText::new(format!("Snap: {} ms", snap_ms))
                        .color(ACCENT)
                        .size(11.0),
                );
            }
        });
        ui.add_space(4.0);

        let avail = ui.available_rect_before_wrap();

        // Handle Ctrl + Wheel zoom & horizontal scroll over timeline
        if ui.rect_contains_pointer(avail) {
            let (ctrl, scroll_delta) = ui.input(|i| (i.modifiers.ctrl, i.smooth_scroll_delta));
            if ctrl && scroll_delta.y.abs() > 0.1 {
                let factor = if scroll_delta.y > 0.0 { 1.12 } else { 0.89 };
                self.px_per_sec = (self.px_per_sec * factor).clamp(15.0, 400.0);
            } else if scroll_delta.x.abs() > 0.1 {
                self.scroll_x_px = (self.scroll_x_px - scroll_delta.x).max(0.0);
            }
        }

        let timeline_width = (avail.width() - HEADER_WIDTH).max(200.0);
        let max_scroll = ((total_ms as f32 / 1000.0) * self.px_per_sec - timeline_width * 0.5)
            .max(0.0);
        self.scroll_x_px = self.scroll_x_px.clamp(0.0, max_scroll);

        // Ruler row
        let (ruler_rect, ruler_resp) = ui.allocate_exact_size(
            Vec2::new(avail.width(), RULER_HEIGHT),
            Sense::click_and_drag(),
        );
        let ruler_tracks_rect = Rect::from_min_max(
            Pos2::new(ruler_rect.left() + HEADER_WIDTH, ruler_rect.top()),
            ruler_rect.max,
        );

        let beats_key = (
            project.beats.raw_beats.len(),
            project.beats.sensitivity.to_bits(),
            project.beats.min_interval_ms,
        );
        if self.cached_beats_key != beats_key {
            self.cached_beats_key = beats_key;
            self.cached_beats = project.beats.active_beats();
        }

        let painter = ui.painter_at(ruler_rect);
        painter.rect_filled(ruler_rect, 0.0, SURFACE_PANEL);
        painter.line_segment(
            [
                Pos2::new(ruler_rect.left(), ruler_rect.bottom()),
                Pos2::new(ruler_rect.right(), ruler_rect.bottom()),
            ],
            Stroke::new(1.0, BORDER_SUBTLE),
        );

        self.draw_ruler(&painter, ruler_tracks_rect, total_ms);

        // Scrubbing on ruler
        if ruler_resp.drag_started() || ruler_resp.clicked() {
            if let Some(pos) = ruler_resp.interact_pointer_pos() {
                if pos.x >= ruler_tracks_rect.left() {
                    self.drag_mode = DragMode::ScrubRuler;
                    *playhead_ms = self.x_to_ms(pos.x, ruler_tracks_rect.left());
                }
            }
        }
        if matches!(self.drag_mode, DragMode::ScrubRuler) && ruler_resp.dragged() {
            if let Some(pos) = ruler_resp.interact_pointer_pos() {
                *playhead_ms = self.x_to_ms(pos.x, ruler_tracks_rect.left());
            }
        }

        // Scrollable tracks area
        let mut clicked_junction_clip: Option<String> = None;
        let mut mute_toggle_track: Option<String> = None;

        egui::ScrollArea::vertical()
            .id_salt("timeline_tracks_scroll")
            .auto_shrink([false, false])
            .show(ui, |ui| {
                let tracks_area_top = ui.cursor().top();
                let track_count = project.tracks.len();
                let mut playhead_line_bottom = tracks_area_top;

                for track_idx in 0..track_count {
                    let track_id = project.tracks[track_idx].id.clone();
                    let track_kind = project.tracks[track_idx].kind;
                    let track_name = project.tracks[track_idx].name.clone();
                    let track_muted = project.tracks[track_idx].muted;
                    let clips = project.tracks[track_idx].clips.clone();

                    let (row_rect, row_resp) = ui.allocate_exact_size(
                        Vec2::new(avail.width(), TRACK_HEIGHT),
                        Sense::click_and_drag(),
                    );
                    playhead_line_bottom = row_rect.bottom();

                    let header_rect = Rect::from_min_max(
                        row_rect.min,
                        Pos2::new(row_rect.left() + HEADER_WIDTH, row_rect.bottom()),
                    );
                    let lane_rect = Rect::from_min_max(
                        Pos2::new(row_rect.left() + HEADER_WIDTH, row_rect.top()),
                        row_rect.max,
                    );

                    // Track header
                    let header_painter = ui.painter_at(header_rect);
                    header_painter.rect_filled(header_rect, 0.0, SURFACE_CARD);
                    header_painter.line_segment(
                        [
                            Pos2::new(header_rect.right(), header_rect.top()),
                            Pos2::new(header_rect.right(), header_rect.bottom()),
                        ],
                        Stroke::new(1.0, BORDER_SUBTLE),
                    );
                    header_painter.text(
                        Pos2::new(header_rect.left() + 10.0, header_rect.top() + 14.0),
                        Align2::LEFT_TOP,
                        &track_name,
                        FontId::proportional(13.0),
                        TEXT_PRIMARY,
                    );
                    let kind_label = match track_kind {
                        TrackKind::Video => "VIDEO",
                        TrackKind::Audio => "AUDIO",
                    };
                    header_painter.text(
                        Pos2::new(header_rect.left() + 10.0, header_rect.top() + 34.0),
                        Align2::LEFT_TOP,
                        kind_label,
                        FontId::proportional(10.0),
                        TEXT_SECONDARY,
                    );

                    // Mute button in header
                    let mute_rect = Rect::from_min_size(
                        Pos2::new(header_rect.right() - 32.0, header_rect.top() + 18.0),
                        Vec2::new(24.0, 22.0),
                    );
                    let mute_resp = ui.interact(
                        mute_rect,
                        ui.scope_id().with(("mute", &track_id)),
                        Sense::click(),
                    );
                    header_painter.rect_filled(
                        mute_rect,
                        CornerRadius::same(4),
                        if track_muted {
                            Color32::from_rgb(0x6B, 0x26, 0x26)
                        } else {
                            SURFACE_RAISED
                        },
                    );
                    header_painter.text(
                        mute_rect.center(),
                        Align2::CENTER_CENTER,
                        "M",
                        FontId::proportional(11.0),
                        TEXT_PRIMARY,
                    );
                    if mute_resp.clicked() {
                        mute_toggle_track = Some(track_id.clone());
                    }

                    // Track lane background
                    let lane_painter = ui.painter_at(lane_rect);
                    lane_painter.rect_filled(lane_rect, 0.0, BG_CANVAS);
                    lane_painter.line_segment(
                        [
                            Pos2::new(lane_rect.left(), lane_rect.bottom()),
                            Pos2::new(lane_rect.right(), lane_rect.bottom()),
                        ],
                        Stroke::new(1.0, BORDER_SUBTLE),
                    );

                    // Draw clips
                    for (c_idx, clip) in clips.iter().enumerate() {
                        let start_x = self.ms_to_x(clip.timeline_start_ms, lane_rect.left());
                        let end_x = self.ms_to_x(clip.timeline_end_ms(), lane_rect.left());
                        if end_x < lane_rect.left() || start_x > lane_rect.right() {
                            continue;
                        }

                        let clip_rect = Rect::from_min_max(
                            Pos2::new(start_x.max(lane_rect.left()), lane_rect.top() + 4.0),
                            Pos2::new(end_x.min(lane_rect.right()), lane_rect.bottom() - 4.0),
                        );
                        if clip_rect.width() < 2.0 {
                            continue;
                        }

                        let is_selected = selected_clip_id.as_deref() == Some(clip.id.as_str());
                        let base_fill = match track_kind {
                            TrackKind::Video => Color32::from_rgb(0x22, 0x24, 0x2E),
                            TrackKind::Audio => Color32::from_rgb(0x1D, 0x29, 0x26),
                        };
                        lane_painter.rect_filled(clip_rect, CornerRadius::same(5), base_fill);

                        // Thumbnails or waveform
                        if let Some(asset) = project.assets.iter().find(|a| a.id == clip.asset_id) {
                            if track_kind == TrackKind::Video {
                                if let Some(texs) = thumbnails.get(&asset.id) {
                                    if !texs.is_empty() {
                                        let thumb_w = (clip_rect.height() * 1.4).max(24.0);
                                        let mut x = clip_rect.left();
                                        let mut t_i = 0;
                                        while x < clip_rect.right() {
                                            let w = (clip_rect.right() - x).min(thumb_w);
                                            let r = Rect::from_min_size(
                                                Pos2::new(x, clip_rect.top()),
                                                Vec2::new(w, clip_rect.height()),
                                            );
                                            let tex = &texs[t_i % texs.len()];
                                            lane_painter.image(
                                                tex.id(),
                                                r,
                                                Rect::from_min_max(
                                                    Pos2::ZERO,
                                                    Pos2::new(1.0, 1.0),
                                                ),
                                                Color32::from_rgba_unmultiplied(255, 255, 255, 160),
                                            );
                                            x += thumb_w;
                                            t_i += 1;
                                        }
                                    }
                                }
                            }
                            if !asset.waveform_peaks.is_empty() {
                                Self::draw_waveform(
                                    &lane_painter,
                                    clip_rect,
                                    &asset.waveform_peaks,
                                );
                            }

                            lane_painter.text(
                                Pos2::new(clip_rect.left() + 6.0, clip_rect.top() + 4.0),
                                Align2::LEFT_TOP,
                                &asset.display_name,
                                FontId::proportional(11.0),
                                TEXT_PRIMARY,
                            );
                        }

                        if let Some(tr) = &clip.transition_in {
                            lane_painter.text(
                                Pos2::new(clip_rect.left() + 6.0, clip_rect.bottom() - 14.0),
                                Align2::LEFT_TOP,
                                format!("⇄ {}", tr.transition_id),
                                FontId::proportional(10.0),
                                ACCENT,
                            );
                        }

                        // Selection border & trim handles
                        let border_stroke = if is_selected {
                            Stroke::new(1.5, ACCENT)
                        } else {
                            Stroke::new(1.0, BORDER_SUBTLE)
                        };
                        lane_painter.rect_stroke(
                            clip_rect,
                            CornerRadius::same(5),
                            border_stroke,
                            egui::StrokeKind::Inside,
                        );

                        // '+' button at junction between two adjacent video clips
                        if track_kind == TrackKind::Video && c_idx > 0 {
                            let prev_end = clips[c_idx - 1].timeline_end_ms();
                            if clip.timeline_start_ms.abs_diff(prev_end) <= 50 {
                                let jx = self.ms_to_x(clip.timeline_start_ms, lane_rect.left());
                                let btn_rect = Rect::from_center_size(
                                    Pos2::new(jx, lane_rect.center().y),
                                    Vec2::new(18.0, 18.0),
                                );
                                let btn_resp = ui.interact(
                                    btn_rect,
                                    ui.scope_id().with(("junction", &clip.id)),
                                    Sense::click(),
                                );
                                lane_painter.rect_filled(
                                    btn_rect,
                                    CornerRadius::same(4),
                                    if clip.transition_in.is_some() {
                                        ACCENT
                                    } else {
                                        SURFACE_RAISED
                                    },
                                );
                                lane_painter.text(
                                    btn_rect.center(),
                                    Align2::CENTER_CENTER,
                                    "+",
                                    FontId::proportional(12.0),
                                    if clip.transition_in.is_some() {
                                        BG_CANVAS
                                    } else {
                                        TEXT_PRIMARY
                                    },
                                );
                                if btn_resp.clicked() {
                                    clicked_junction_clip = Some(clip.id.clone());
                                }
                            }
                        }

                        // Hover cursor for trim handles
                        if let Some(hover_pos) = ui.ctx().pointer_hover_pos() {
                            if clip_rect.contains(hover_pos)
                                && ((hover_pos.x - start_x).abs() <= TRIM_HANDLE_PX
                                    || (hover_pos.x - end_x).abs() <= TRIM_HANDLE_PX)
                            {
                                ui.ctx().set_cursor_icon(CursorIcon::ResizeHorizontal);
                            }
                        }
                    }

                    // Handle clip click / drag start in this lane
                    if row_resp.clicked() || row_resp.drag_started() {
                        if let Some(pos) = row_resp.interact_pointer_pos() {
                            if lane_rect.contains(pos) {
                                let mut hit = None;
                                for clip in &clips {
                                    let sx = self.ms_to_x(clip.timeline_start_ms, lane_rect.left());
                                    let ex = self.ms_to_x(clip.timeline_end_ms(), lane_rect.left());
                                    if pos.x >= sx - 4.0 && pos.x <= ex + 4.0 {
                                        hit = Some((clip.clone(), sx, ex));
                                        break;
                                    }
                                }

                                if let Some((clip, sx, ex)) = hit {
                                    *selected_clip_id = Some(clip.id.clone());
                                    if row_resp.drag_started() {
                                        history.begin_gesture(project.clone());
                                        if (pos.x - sx).abs() <= TRIM_HANDLE_PX {
                                            self.drag_mode = DragMode::TrimClip {
                                                clip_id: clip.id,
                                                edge: TrimEdge::Start,
                                            };
                                        } else if (pos.x - ex).abs() <= TRIM_HANDLE_PX {
                                            self.drag_mode = DragMode::TrimClip {
                                                clip_id: clip.id,
                                                edge: TrimEdge::End,
                                            };
                                        } else {
                                            let pointer_ms =
                                                self.x_to_ms(pos.x, lane_rect.left()) as i64;
                                            let grab_offset_ms =
                                                pointer_ms - clip.timeline_start_ms as i64;
                                            self.drag_mode = DragMode::MoveClip {
                                                clip_id: clip.id,
                                                track_id: track_id.clone(),
                                                grab_offset_ms,
                                            };
                                        }
                                    }
                                } else if row_resp.clicked() {
                                    *playhead_ms = self.x_to_ms(pos.x, lane_rect.left());
                                }
                            }
                        }
                    }

                    ui.add_space(TRACK_GAP);
                }

                // Active drag update
                if ui.input(|i| i.pointer.any_down()) {
                    if let Some(pos) = ui.ctx().pointer_latest_pos() {
                        let lane_left = avail.left() + HEADER_WIDTH;
                        match self.drag_mode.clone() {
                            DragMode::MoveClip {
                                clip_id,
                                track_id,
                                grab_offset_ms,
                            } => {
                                let pointer_ms = self.x_to_ms(pos.x, lane_left) as i64;
                                let target_start = (pointer_ms - grab_offset_ms).max(0) as u64;
                                history.ensure_gesture_committed();
                                if let Ok(fb) = move_clip(
                                    project,
                                    &clip_id,
                                    &track_id,
                                    target_start,
                                    snap_threshold_ms,
                                    Some(*playhead_ms),
                                ) {
                                    self.last_snap_ms = fb.snap_time_ms;
                                }
                            }
                            DragMode::TrimClip { clip_id, edge } => {
                                let target_ms = self.x_to_ms(pos.x, lane_left);
                                history.ensure_gesture_committed();
                                if let Ok(fb) = trim_clip(
                                    project,
                                    &clip_id,
                                    edge,
                                    target_ms,
                                    snap_threshold_ms,
                                    Some(*playhead_ms),
                                ) {
                                    self.last_snap_ms = fb.snap_time_ms;
                                }
                            }
                            DragMode::ScrubRuler | DragMode::None => {}
                        }
                    }
                } else if !matches!(self.drag_mode, DragMode::None) {
                    self.drag_mode = DragMode::None;
                    self.last_snap_ms = None;
                }

                // Playhead vertical line across all tracks
                let ph_x = self.ms_to_x(*playhead_ms, avail.left() + HEADER_WIDTH);
                if ph_x >= avail.left() + HEADER_WIDTH && ph_x <= avail.right() {
                    let ph_painter = ui.painter_at(Rect::from_min_max(
                        Pos2::new(avail.left() + HEADER_WIDTH, tracks_area_top),
                        Pos2::new(avail.right(), playhead_line_bottom),
                    ));
                    ph_painter.line_segment(
                        [
                            Pos2::new(ph_x, tracks_area_top),
                            Pos2::new(ph_x, playhead_line_bottom),
                        ],
                        Stroke::new(1.5, ACCENT),
                    );
                }
            });

        if let Some(tid) = mute_toggle_track {
            history.push_snapshot(project.clone());
            let _ = toggle_track_mute(project, &tid);
        }

        if let Some(cid) = clicked_junction_clip {
            self.transition_popup_clip_id = Some(cid);
        }

        self.show_transition_picker(ui.ctx(), project, history, effects_store);
    }

    fn show_transition_picker(
        &mut self,
        ctx: &egui::Context,
        project: &mut Project,
        history: &mut ProjectHistory,
        effects_store: &EffectsStore,
    ) {
        let Some(clip_id) = self.transition_popup_clip_id.clone() else {
            return;
        };
        let mut open = true;
        egui::Window::new("Выбор перехода")
            .open(&mut open)
            .collapsible(false)
            .resizable(false)
            .anchor(egui::Align2::CENTER_CENTER, Vec2::ZERO)
            .show(ctx, |ui| {
                let transitions = effects_store.installed_transitions();
                if transitions.is_empty() {
                    ui.label("Нет скачанных переходов. Откройте вкладку «Эффекты» слева.");
                } else {
                    for tr in transitions {
                        if ui.button(&tr.manifest.name).clicked() {
                            let mut params = BTreeMap::new();
                            for p in &tr.manifest.params {
                                params.insert(p.key.clone(), p.default);
                            }
                            history.push_snapshot(project.clone());
                            let _ = set_clip_transition_in(
                                project,
                                &clip_id,
                                &tr.manifest.id,
                                MIN_TRANSITION_DURATION_MS.max(400),
                                params,
                            );
                            self.transition_popup_clip_id = None;
                        }
                    }
                }
                ui.separator();
                if ui.button("Убрать переход").clicked() {
                    history.push_snapshot(project.clone());
                    let _ = clear_clip_transition_in(project, &clip_id);
                    self.transition_popup_clip_id = None;
                }
            });
        if !open {
            self.transition_popup_clip_id = None;
        }
    }

    fn draw_ruler(&self, painter: &Painter, rect: Rect, total_ms: u64) {
        let step_ms = if self.px_per_sec >= 120.0 {
            500_u64
        } else if self.px_per_sec >= 40.0 {
            1_000_u64
        } else {
            5_000_u64
        };

        let mut t = 0_u64;
        while t <= total_ms + step_ms {
            let x = self.ms_to_x(t, rect.left());
            if x >= rect.left() && x <= rect.right() {
                painter.line_segment(
                    [Pos2::new(x, rect.bottom() - 8.0), Pos2::new(x, rect.bottom())],
                    Stroke::new(1.0, BORDER_SUBTLE),
                );
                let secs = t / 1000;
                let mins = secs / 60;
                let rem_s = secs % 60;
                painter.text(
                    Pos2::new(x + 3.0, rect.top() + 4.0),
                    Align2::LEFT_TOP,
                    format!("{mins:02}:{rem_s:02}"),
                    FontId::proportional(10.0),
                    TEXT_SECONDARY,
                );
            }
            t += step_ms;
        }

        // Beat markers on ruler
        for beat in &self.cached_beats {
            let x = self.ms_to_x(beat.time_ms, rect.left());
            if x >= rect.left() && x <= rect.right() {
                let h = 6.0 + beat.strength.clamp(0.0, 1.0) * 8.0;
                painter.line_segment(
                    [Pos2::new(x, rect.bottom() - h), Pos2::new(x, rect.bottom())],
                    Stroke::new(1.5, Color32::from_rgb(0xC8, 0xC8, 0xD8)),
                );
            }
        }
    }

    fn draw_waveform(painter: &Painter, rect: Rect, peaks: &[f32]) {
        if peaks.is_empty() {
            return;
        }
        let bar_count = (rect.width() / 3.0).floor().max(1.0) as usize;
        let center_y = rect.center().y;
        let half_h = rect.height() * 0.42;
        for i in 0..bar_count {
            let idx = (i * peaks.len()) / bar_count;
            let amp = peaks[idx].clamp(0.05, 1.0) * half_h;
            let x = rect.left() + i as f32 * 3.0 + 1.0;
            painter.line_segment(
                [Pos2::new(x, center_y - amp), Pos2::new(x, center_y + amp)],
                Stroke::new(1.5, Color32::from_rgba_unmultiplied(244, 244, 247, 110)),
            );
        }
    }

    fn ms_to_x(&self, ms: u64, origin_x: f32) -> f32 {
        origin_x + (ms as f32 / 1000.0) * self.px_per_sec - self.scroll_x_px
    }

    fn x_to_ms(&self, x: f32, origin_x: f32) -> u64 {
        let px = (x - origin_x + self.scroll_x_px).max(0.0);
        ((px / self.px_per_sec) * 1000.0).round() as u64
    }
}
