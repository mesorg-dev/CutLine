use std::collections::HashMap;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{mpsc, Arc};

use cutline_core::{
    frame_duration_ms, map_clip_timeline_to_source_ms, recommended_bitrate_kbps,
    total_timeline_duration_ms, BitrateMode, ExportConfig, ExportFormat, Project, TrackKind,
    VideoCodec,
};
use eframe::egui::{self, Align, Layout, RichText, Vec2};

use crate::effects_store::InstalledEffect;
use crate::media::{FfmpegCliBackend, MediaBackend};
use crate::renderer::WgpuFrameRenderer;
use crate::theme::{ACCENT, BG_CANVAS, DANGER, TEXT_SECONDARY};

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

fn silent_command(program: &Path) -> Command {
    let mut cmd = Command::new(program);
    #[cfg(target_os = "windows")]
    cmd.creation_flags(CREATE_NO_WINDOW);
    cmd
}

pub struct ExportDialog {
    pub open: bool,
    config: ExportConfig,
    manual_kbps: u32,
    output_path: Option<PathBuf>,

    is_exporting: bool,
    progress_pct: Arc<AtomicU32>,
    cancelled: Arc<AtomicBool>,
    done_rx: Option<mpsc::Receiver<Result<PathBuf, String>>>,
    status_message: Option<String>,
    status_is_error: bool,
}

impl ExportDialog {
    pub fn new(defaults: ExportConfig) -> Self {
        let manual_kbps = match defaults.bitrate_mode {
            BitrateMode::Auto => 8_000,
            BitrateMode::ManualKbps(v) => v,
        };
        Self {
            open: false,
            config: defaults,
            manual_kbps,
            output_path: None,
            is_exporting: false,
            progress_pct: Arc::new(AtomicU32::new(0)),
            cancelled: Arc::new(AtomicBool::new(false)),
            done_rx: None,
            status_message: None,
            status_is_error: false,
        }
    }

    pub fn open_with_defaults(&mut self, defaults: ExportConfig) {
        self.config = defaults;
        self.open = true;
        self.status_message = None;
        self.status_is_error = false;
    }

    pub fn ui(
        &mut self,
        ctx: &egui::Context,
        project: &Project,
        ffmpeg_backend: &FfmpegCliBackend,
        installed_effects: &HashMap<String, InstalledEffect>,
    ) {
        if let Some(rx) = &self.done_rx {
            if let Ok(res) = rx.try_recv() {
                self.is_exporting = false;
                self.done_rx = None;
                match res {
                    Ok(path) => {
                        self.status_message = Some(format!("Экспорт завершён: {}", path.display()));
                        self.status_is_error = false;
                    }
                    Err(err) => {
                        self.status_message = Some(err);
                        self.status_is_error = true;
                    }
                }
            }
        }

        if !self.open {
            return;
        }

        let mut open = self.open;
        egui::Window::new("Экспорт видео")
            .open(&mut open)
            .collapsible(false)
            .resizable(false)
            .anchor(egui::Align2::CENTER_CENTER, Vec2::ZERO)
            .fixed_size(Vec2::new(430.0, 360.0))
            .show(ctx, |ui| {
                ui.add_enabled_ui(!self.is_exporting, |ui| {
                    ui.horizontal(|ui| {
                        ui.label(RichText::new("Формат:").color(TEXT_SECONDARY));
                        ui.selectable_value(&mut self.config.format, ExportFormat::Mp4, "MP4");
                        ui.selectable_value(&mut self.config.format, ExportFormat::Mkv, "MKV");
                    });

                    ui.horizontal(|ui| {
                        ui.label(RichText::new("Кодек:").color(TEXT_SECONDARY));
                        ui.selectable_value(&mut self.config.codec, VideoCodec::H264, "H.264");
                        ui.selectable_value(&mut self.config.codec, VideoCodec::H265, "H.265");
                    });

                    let auto_kbps = recommended_bitrate_kbps(
                        project.meta.resolution,
                        project.meta.fps,
                        self.config.codec,
                    );
                    let mut is_auto = matches!(self.config.bitrate_mode, BitrateMode::Auto);
                    ui.horizontal(|ui| {
                        ui.label(RichText::new("Битрейт видео:").color(TEXT_SECONDARY));
                        if ui
                            .selectable_label(is_auto, format!("Авто ({auto_kbps} kbps)"))
                            .clicked()
                        {
                            is_auto = true;
                            self.config.bitrate_mode = BitrateMode::Auto;
                        }
                        if ui.selectable_label(!is_auto, "Ручной").clicked() {
                            is_auto = false;
                            self.config.bitrate_mode = BitrateMode::ManualKbps(self.manual_kbps);
                        }
                    });
                    if !is_auto {
                        ui.horizontal(|ui| {
                            ui.label("kbps:");
                            if ui
                                .add(egui::DragValue::new(&mut self.manual_kbps).range(500..=100_000))
                                .changed()
                            {
                                self.config.bitrate_mode =
                                    BitrateMode::ManualKbps(self.manual_kbps);
                            }
                        });
                    }

                    ui.horizontal(|ui| {
                        ui.label(RichText::new("Аудиобитрейт (kbps):").color(TEXT_SECONDARY));
                        ui.add(
                            egui::DragValue::new(&mut self.config.audio_bitrate_kbps)
                                .range(64..=320)
                                .speed(8.0),
                        );
                    });

                    ui.add_space(6.0);
                    ui.horizontal(|ui| {
                        let path_text = self
                            .output_path
                            .as_ref()
                            .map(|p| p.display().to_string())
                            .unwrap_or_else(|| "Не выбран...".to_string());
                        ui.label(RichText::new(path_text).size(12.0).color(TEXT_SECONDARY));
                        if ui.button("Выбрать путь...").clicked() {
                            let ext = match self.config.format {
                                ExportFormat::Mp4 => "mp4",
                                ExportFormat::Mkv => "mkv",
                            };
                            let default_name = format!("{}.{ext}", project.meta.name);
                            if let Some(p) = rfd::FileDialog::new()
                                .set_file_name(&default_name)
                                .add_filter("Video", &[ext])
                                .save_file()
                            {
                                self.output_path = Some(p);
                            }
                        }
                    });
                });

                ui.add_space(10.0);
                if self.is_exporting {
                    let pct = self.progress_pct.load(Ordering::Relaxed).min(100);
                    ui.add(
                        egui::ProgressBar::new(pct as f32 / 100.0)
                            .text(format!("Экспорт: {pct}%")),
                    );
                    ctx.request_repaint();
                }

                if let Some(msg) = &self.status_message {
                    ui.add_space(6.0);
                    ui.label(RichText::new(msg).color(if self.status_is_error {
                        DANGER
                    } else {
                        ACCENT
                    }));
                }

                ui.add_space(12.0);
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if self.is_exporting {
                        if ui.button(RichText::new("Отменить").color(DANGER)).clicked() {
                            self.cancelled.store(true, Ordering::Relaxed);
                        }
                    } else {
                        let can_start =
                            self.output_path.is_some() && ffmpeg_backend.is_available();
                        let start_btn = egui::Button::new(
                            RichText::new("Начать экспорт").color(BG_CANVAS).strong(),
                        )
                        .fill(ACCENT);
                        if ui.add_enabled(can_start, start_btn).clicked() {
                            self.start_export(
                                ctx.clone(),
                                project.clone(),
                                ffmpeg_backend.clone(),
                                installed_effects.clone(),
                            );
                        }
                        if ui.button("Закрыть").clicked() {
                            self.open = false;
                        }
                    }
                });
            });

        if !open && !self.is_exporting {
            self.open = false;
        }
    }

    fn start_export(
        &mut self,
        ctx: egui::Context,
        project: Project,
        ffmpeg_backend: FfmpegCliBackend,
        installed_effects: HashMap<String, InstalledEffect>,
    ) {
        let Some(out_path) = self.output_path.clone() else {
            return;
        };

        self.is_exporting = true;
        self.progress_pct.store(0, Ordering::Relaxed);
        self.cancelled.store(false, Ordering::Relaxed);
        self.status_message = None;
        self.status_is_error = false;

        let progress = Arc::clone(&self.progress_pct);
        let cancelled = Arc::clone(&self.cancelled);
        let config = self.config;
        let (tx, rx) = mpsc::channel();
        self.done_rx = Some(rx);

        std::thread::spawn(move || {
            let res = run_export_pipeline(
                &project,
                &out_path,
                config,
                &ffmpeg_backend,
                &installed_effects,
                &progress,
                &cancelled,
                &ctx,
            );
            let _ = tx.send(res);
            ctx.request_repaint();
        });
    }
}

#[allow(clippy::too_many_arguments)]
fn run_export_pipeline(
    project: &Project,
    out_path: &Path,
    config: ExportConfig,
    backend: &FfmpegCliBackend,
    installed: &HashMap<String, InstalledEffect>,
    progress: &AtomicU32,
    cancelled: &AtomicBool,
    ctx: &egui::Context,
) -> Result<PathBuf, String> {
    let ffmpeg = backend
        .ffmpeg_path()
        .ok_or_else(|| "FFmpeg не найден".to_string())?;
    let total_ms = total_timeline_duration_ms(project);
    if total_ms == 0 {
        return Err("Таймлайн пуст — нечего экспортировать".to_string());
    }

    let width = project.meta.resolution.width;
    let height = project.meta.resolution.height;
    let fps = project.meta.fps.max(1);
    let step_ms = frame_duration_ms(fps).max(1);
    let total_frames = ((total_ms as f64 * fps as f64) / 1000.0).ceil().max(1.0) as u64;

    let mut renderer = WgpuFrameRenderer::new_headless()?;

    let video_kbps = match config.bitrate_mode {
        BitrateMode::Auto => recommended_bitrate_kbps(project.meta.resolution, fps, config.codec),
        BitrateMode::ManualKbps(v) => v.max(500),
    };
    let vcodec = match config.codec {
        VideoCodec::H264 => "libx264",
        VideoCodec::H265 => "libx265",
    };

    // Optional audio mix
    let temp_audio = build_mixed_audio_wav(project, ffmpeg, total_ms);

    let mut cmd = silent_command(ffmpeg);
    cmd.args([
        "-y",
        "-v",
        "error",
        "-f",
        "rawvideo",
        "-pix_fmt",
        "rgba",
        "-s",
        &format!("{width}x{height}"),
        "-r",
        &fps.to_string(),
        "-i",
        "-",
    ]);
    if let Some(ref wav) = temp_audio {
        cmd.args(["-i"]).arg(wav);
    }
    cmd.args([
        "-c:v",
        vcodec,
        "-b:v",
        &format!("{video_kbps}k"),
        "-pix_fmt",
        "yuv420p",
    ]);
    if temp_audio.is_some() {
        cmd.args([
            "-c:a",
            "aac",
            "-b:a",
            &format!("{}k", config.audio_bitrate_kbps),
            "-shortest",
        ]);
    }
    cmd.arg(out_path)
        .stdin(Stdio::piped())
        .stderr(Stdio::piped());

    let mut child = cmd
        .spawn()
        .map_err(|e| format!("Не удалось запустить ffmpeg для экспорта: {e}"))?;
    let mut stdin = child
        .stdin
        .take()
        .ok_or_else(|| "Не удалось открыть stdin ffmpeg".to_string())?;

    let black_frame = vec![0_u8; (width * height * 4) as usize];

    for frame_idx in 0..total_frames {
        if cancelled.load(Ordering::Relaxed) {
            let _ = child.kill();
            if let Some(wav) = temp_audio {
                let _ = std::fs::remove_file(wav);
            }
            return Err("Экспорт отменён пользователем".to_string());
        }

        let t_ms = (frame_idx * step_ms).min(total_ms);
        let rgba = if let Some((clip, asset_path)) = find_active_video_clip(project, t_ms) {
            let local_ms = t_ms.saturating_sub(clip.timeline_start_ms);
            let source_ms = map_clip_timeline_to_source_ms(project, &clip.id, local_ms)
                .unwrap_or(clip.source_in_ms);
            if let Ok(decoded) = backend.extract_frame_rgba(&asset_path, source_ms, width, height)
            {
                renderer.render_to_rgba(
                    &decoded.rgba,
                    decoded.width,
                    decoded.height,
                    width,
                    height,
                    Some(&clip),
                    local_ms,
                    installed,
                )
            } else {
                black_frame.clone()
            }
        } else {
            black_frame.clone()
        };

        if stdin.write_all(&rgba).is_err() {
            break;
        }

        let pct = (((frame_idx + 1) * 100) / total_frames).min(100) as u32;
        progress.store(pct, Ordering::Relaxed);
        ctx.request_repaint();
    }

    drop(stdin);
    let status = child
        .wait()
        .map_err(|e| format!("Ошибка ожидания ffmpeg: {e}"))?;
    if let Some(wav) = temp_audio {
        let _ = std::fs::remove_file(wav);
    }

    if !status.success() {
        return Err("FFmpeg завершился с ошибкой при экспорте".to_string());
    }
    Ok(out_path.to_path_buf())
}

fn find_active_video_clip(
    project: &Project,
    t_ms: u64,
) -> Option<(cutline_core::TimelineClip, PathBuf)> {
    for track in &project.tracks {
        if track.kind != TrackKind::Video || track.muted {
            continue;
        }
        for clip in &track.clips {
            if t_ms >= clip.timeline_start_ms && t_ms < clip.timeline_end_ms() {
                if let Some(asset) = project.assets.iter().find(|a| a.id == clip.asset_id) {
                    return Some((clip.clone(), PathBuf::from(&asset.source_path)));
                }
            }
        }
    }
    None
}

fn build_mixed_audio_wav(project: &Project, ffmpeg: &Path, total_ms: u64) -> Option<PathBuf> {
    let mut audio_clips = Vec::new();
    for track in &project.tracks {
        if track.kind != TrackKind::Audio || track.muted {
            continue;
        }
        for clip in &track.clips {
            if let Some(asset) = project.assets.iter().find(|a| a.id == clip.asset_id) {
                audio_clips.push((clip.clone(), PathBuf::from(&asset.source_path)));
            }
        }
    }
    if audio_clips.is_empty() {
        return None;
    }

    let out_wav = std::env::temp_dir().join(format!("cutline_mix_{}.wav", uuid::Uuid::new_v4()));
    let mut cmd = silent_command(ffmpeg);
    cmd.args(["-y", "-v", "error"]);

    let mut filter_parts = Vec::new();
    let mut mix_labels = Vec::new();

    for (idx, (clip, path)) in audio_clips.iter().enumerate() {
        let ss = format!("{:.3}", clip.source_in_ms as f64 / 1000.0);
        let dur = format!("{:.3}", clip.timeline_duration_ms() as f64 / 1000.0);
        cmd.args(["-ss", &ss, "-t", &dur, "-i"]).arg(path);

        let delay = clip.timeline_start_ms;
        filter_parts.push(format!("[{idx}:a]adelay={delay}|{delay}[a{idx}]"));
        mix_labels.push(format!("[a{idx}]"));
    }

    let total_sec = format!("{:.3}", total_ms as f64 / 1000.0);
    let filter = format!(
        "{};{}amix=inputs={}:duration=longest:normalize=0,atrim=0:{total_sec}[outa]",
        filter_parts.join(";"),
        mix_labels.join(""),
        audio_clips.len()
    );

    cmd.args(["-filter_complex", &filter, "-map", "[outa]", "-ar", "44100", "-ac", "2"])
        .arg(&out_wav);

    if cmd.status().is_ok_and(|s| s.success()) && out_wav.is_file() {
        Some(out_wav)
    } else {
        None
    }
}
