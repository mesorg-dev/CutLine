use std::collections::{HashMap, VecDeque};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{mpsc, Arc, Mutex};

use cutline_audio::{analyze_audio, AudioAnalysis, BeatFocus};
use cutline_core::{ProxyConfig, ProxyQuality, ProxyResolution};
use eframe::egui;

use crate::storage::proxies_dir;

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

#[derive(Debug, Clone)]
pub struct MediaProbe {
    pub duration_ms: u64,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub fps: Option<f32>,
    pub has_audio: bool,
    pub is_still_image: bool,
}

#[derive(Debug, Clone)]
pub struct DecodedFrame {
    pub width: u32,
    pub height: u32,
    pub rgba: Vec<u8>,
}

pub trait MediaBackend: Send + Sync {
    fn is_available(&self) -> bool;
    #[allow(dead_code)]
    fn ffmpeg_path(&self) -> Option<&Path>;
    #[allow(dead_code)]
    fn ffprobe_path(&self) -> Option<&Path>;
    fn probe_media(&self, path: &Path) -> Result<MediaProbe, String>;
    fn extract_frame_rgba(
        &self,
        path: &Path,
        time_ms: u64,
        max_width: u32,
        max_height: u32,
    ) -> Result<DecodedFrame, String>;
    fn generate_thumbnails(
        &self,
        path: &Path,
        duration_ms: u64,
        count: usize,
        thumb_height: u32,
    ) -> Result<Vec<DecodedFrame>, String>;
    fn generate_proxy(
        &self,
        source_path: &Path,
        out_path: &Path,
        config: &ProxyConfig,
    ) -> Result<(), String>;
    fn extract_wav_for_analysis(&self, source_path: &Path, out_wav: &Path) -> Result<(), String>;
}

#[derive(Debug, Clone, Default)]
pub struct FfmpegCliBackend {
    ffmpeg: Option<PathBuf>,
    ffprobe: Option<PathBuf>,
}

impl FfmpegCliBackend {
    /// Searches `./ffmpeg/` next to the executable, then system `PATH`.
    pub fn discover() -> Self {
        let mut candidates = Vec::new();
        if let Ok(exe) = std::env::current_exe() {
            if let Some(dir) = exe.parent() {
                candidates.push(dir.join("ffmpeg"));
                candidates.push(dir.to_path_buf());
            }
        }

        for dir in candidates {
            let backend = Self::from_dir(&dir);
            if backend.is_available() {
                return backend;
            }
        }

        // Check system PATH
        let ffmpeg = find_in_path("ffmpeg");
        let ffprobe = find_in_path("ffprobe");
        Self { ffmpeg, ffprobe }
    }

    pub fn from_dir(dir: &Path) -> Self {
        let ffmpeg_name = if cfg!(windows) { "ffmpeg.exe" } else { "ffmpeg" };
        let ffprobe_name = if cfg!(windows) { "ffprobe.exe" } else { "ffprobe" };

        let ffmpeg = dir.join(ffmpeg_name);
        let ffprobe = dir.join(ffprobe_name);

        Self {
            ffmpeg: ffmpeg.is_file().then_some(ffmpeg),
            ffprobe: ffprobe.is_file().then_some(ffprobe),
        }
    }

    pub fn set_custom_dir(&mut self, dir: &Path) -> bool {
        let candidate = if dir.is_file() {
            dir.parent().unwrap_or(dir)
        } else {
            dir
        };
        let discovered = Self::from_dir(candidate);
        if discovered.is_available() {
            *self = discovered;
            true
        } else {
            false
        }
    }
}

fn find_in_path(tool: &str) -> Option<PathBuf> {
    let exe_name = if cfg!(windows) {
        format!("{tool}.exe")
    } else {
        tool.to_string()
    };
    let path_var = std::env::var_os("PATH")?;
    for dir in std::env::split_paths(&path_var) {
        let full = dir.join(&exe_name);
        if full.is_file() {
            return Some(full);
        }
    }
    None
}

impl MediaBackend for FfmpegCliBackend {
    fn is_available(&self) -> bool {
        self.ffmpeg.is_some() && self.ffprobe.is_some()
    }

    fn ffmpeg_path(&self) -> Option<&Path> {
        self.ffmpeg.as_deref()
    }

    fn ffprobe_path(&self) -> Option<&Path> {
        self.ffprobe.as_deref()
    }

    fn probe_media(&self, path: &Path) -> Result<MediaProbe, String> {
        let ffprobe = self
            .ffprobe
            .as_ref()
            .ok_or_else(|| "ffprobe не найден".to_string())?;

        let output = silent_command(ffprobe)
            .args([
                "-v",
                "quiet",
                "-print_format",
                "json",
                "-show_format",
                "-show_streams",
            ])
            .arg(path)
            .output()
            .map_err(|e| format!("Ошибка запуска ffprobe: {e}"))?;

        if !output.status.success() {
            return Err("ffprobe завершился с ошибкой".to_string());
        }

        let json: serde_json::Value = serde_json::from_slice(&output.stdout)
            .map_err(|e| format!("Ошибка разбора вывода ffprobe: {e}"))?;

        let streams = json["streams"].as_array().cloned().unwrap_or_default();
        let video_stream = streams
            .iter()
            .find(|s| s["codec_type"].as_str() == Some("video"));
        let has_audio = streams
            .iter()
            .any(|s| s["codec_type"].as_str() == Some("audio"));

        let width = video_stream
            .and_then(|s| s["width"].as_u64())
            .map(|w| w as u32);
        let height = video_stream
            .and_then(|s| s["height"].as_u64())
            .map(|h| h as u32);
        let fps = video_stream
            .and_then(|s| s["r_frame_rate"].as_str())
            .and_then(parse_ffprobe_rate);

        let format_name = json["format"]["format_name"].as_str().unwrap_or("");
        let ext = path
            .extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        let is_still_image = matches!(
            ext.as_str(),
            "png" | "jpg" | "jpeg" | "webp" | "bmp" | "tiff"
        ) || format_name.contains("image2");

        let duration_sec = json["format"]["duration"]
            .as_str()
            .and_then(|s| s.parse::<f64>().ok())
            .or_else(|| {
                video_stream
                    .and_then(|s| s["duration"].as_str())
                    .and_then(|s| s.parse::<f64>().ok())
            })
            .unwrap_or(if is_still_image { 5.0 } else { 0.0 });

        let duration_ms = ((duration_sec * 1000.0).round() as u64).max(100);

        Ok(MediaProbe {
            duration_ms,
            width,
            height,
            fps,
            has_audio,
            is_still_image,
        })
    }

    fn extract_frame_rgba(
        &self,
        path: &Path,
        time_ms: u64,
        max_width: u32,
        max_height: u32,
    ) -> Result<DecodedFrame, String> {
        let ffmpeg = self
            .ffmpeg
            .as_ref()
            .ok_or_else(|| "ffmpeg не найден".to_string())?;

        // Probe or scale via ffmpeg filter while preserving aspect ratio (even dimensions).
        let time_sec = format!("{:.3}", time_ms as f64 / 1000.0);
        let vf = format!(
            "scale=w={}:h={}:force_original_aspect_ratio=decrease,pad=ceil(iw/2)*2:ceil(ih/2)*2",
            max_width.max(16),
            max_height.max(16)
        );

        let mut child = silent_command(ffmpeg)
            .args(["-v", "error", "-ss", &time_sec, "-i"])
            .arg(path)
            .args([
                "-frames:v",
                "1",
                "-vf",
                &vf,
                "-f",
                "image2pipe",
                "-vcodec",
                "bmp",
                "-",
            ])
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|e| format!("Ошибка запуска ffmpeg: {e}"))?;

        let mut img_bytes = Vec::new();
        if let Some(mut stdout) = child.stdout.take() {
            stdout
                .read_to_end(&mut img_bytes)
                .map_err(|e| format!("Ошибка чтения кадра: {e}"))?;
        }

        let status = child
            .wait()
            .map_err(|e| format!("Ошибка ожидания ffmpeg: {e}"))?;
        if !status.success() || img_bytes.is_empty() {
            return Err("Не удалось извлечь кадр через ffmpeg".to_string());
        }

        let img = image::load_from_memory_with_format(&img_bytes, image::ImageFormat::Bmp)
            .map_err(|e| format!("Ошибка декодирования BMP кадра: {e}"))?
            .to_rgba8();
        let (width, height) = img.dimensions();
        Ok(DecodedFrame {
            width,
            height,
            rgba: img.into_raw(),
        })
    }

    fn generate_thumbnails(
        &self,
        path: &Path,
        duration_ms: u64,
        count: usize,
        thumb_height: u32,
    ) -> Result<Vec<DecodedFrame>, String> {
        let count = count.clamp(1, 16);
        let mut frames = Vec::with_capacity(count);
        for i in 0..count {
            let t = if count == 1 {
                0
            } else {
                (duration_ms * i as u64) / (count as u64)
            };
            if let Ok(frame) =
                self.extract_frame_rgba(path, t, thumb_height * 2, thumb_height.max(24))
            {
                frames.push(frame);
            }
        }
        Ok(frames)
    }

    fn generate_proxy(
        &self,
        source_path: &Path,
        out_path: &Path,
        config: &ProxyConfig,
    ) -> Result<(), String> {
        let ffmpeg = self
            .ffmpeg
            .as_ref()
            .ok_or_else(|| "ffmpeg не найден".to_string())?;

        if let Some(parent) = out_path.parent() {
            std::fs::create_dir_all(parent)
                .map_err(|e| format!("Не удалось создать папку прокси: {e}"))?;
        }

        let short_edge = match config.resolution_preset {
            ProxyResolution::P360 => 360,
            ProxyResolution::P540 => 540,
            ProxyResolution::P720 => 720,
        };
        let crf = match config.quality {
            ProxyQuality::Low => "28",
            ProxyQuality::Medium => "23",
            ProxyQuality::High => "18",
        };
        let fps = config.fps_limit.unwrap_or(30).max(15);
        let gop = ((fps as f64 * config.keyframe_interval_ms as f64) / 1000.0)
            .round()
            .max(1.0) as u32;

        let scale_filter = format!(
            "scale='if(gte(iw,ih),-2,{short_edge})':'if(gte(iw,ih),{short_edge},-2)'"
        );

        let mut cmd = silent_command(ffmpeg);
        cmd.args(["-y", "-v", "error", "-i"])
            .arg(source_path)
            .args([
                "-vf",
                &scale_filter,
                "-r",
                &fps.to_string(),
                "-c:v",
                "libx264",
                "-preset",
                "ultrafast",
                "-crf",
                crf,
                "-g",
                &gop.to_string(),
                "-keyint_min",
                &gop.to_string(),
                "-c:a",
                "aac",
                "-b:a",
                "128k",
            ])
            .arg(out_path);

        let status = cmd
            .status()
            .map_err(|e| format!("Ошибка запуска ffmpeg для прокси: {e}"))?;
        if !status.success() {
            return Err("Генерация прокси завершилась с ошибкой".to_string());
        }
        Ok(())
    }

    fn extract_wav_for_analysis(&self, source_path: &Path, out_wav: &Path) -> Result<(), String> {
        let ffmpeg = self
            .ffmpeg
            .as_ref()
            .ok_or_else(|| "ffmpeg не найден".to_string())?;

        let status = silent_command(ffmpeg)
            .args(["-y", "-v", "error", "-i"])
            .arg(source_path)
            .args(["-vn", "-ac", "1", "-ar", "44100", "-f", "wav"])
            .arg(out_wav)
            .status()
            .map_err(|e| format!("Ошибка запуска ffmpeg для анализа аудио: {e}"))?;

        if !status.success() {
            return Err("Не удалось извлечь аудиодорожку".to_string());
        }
        Ok(())
    }
}

fn parse_ffprobe_rate(rate: &str) -> Option<f32> {
    let (num, den) = rate.split_once('/')?;
    let n: f32 = num.parse().ok()?;
    let d: f32 = den.parse().ok()?;
    if d > 0.0 && n > 0.0 {
        Some(n / d)
    } else {
        None
    }
}

/// Bounded LRU cache for decoded preview frames.
pub struct FrameCache {
    capacity: usize,
    order: VecDeque<(String, u64)>,
    map: HashMap<(String, u64), Arc<DecodedFrame>>,
}

impl FrameCache {
    pub fn new(capacity: usize) -> Self {
        Self {
            capacity: capacity.max(4),
            order: VecDeque::new(),
            map: HashMap::new(),
        }
    }

    pub fn get(&mut self, path: &str, bucket_ms: u64) -> Option<Arc<DecodedFrame>> {
        let key = (path.to_string(), bucket_ms);
        if self.map.contains_key(&key) {
            self.order.retain(|k| k != &key);
            self.order.push_back(key.clone());
            self.map.get(&key).cloned()
        } else {
            None
        }
    }

    pub fn insert(&mut self, path: String, bucket_ms: u64, frame: DecodedFrame) {
        let key = (path, bucket_ms);
        if self.map.contains_key(&key) {
            self.order.retain(|k| k != &key);
        } else if self.map.len() >= self.capacity {
            if let Some(oldest) = self.order.pop_front() {
                self.map.remove(&oldest);
            }
        }
        self.order.push_back(key.clone());
        self.map.insert(key, Arc::new(frame));
    }
}

#[derive(Debug, Clone)]
pub struct PreviewFrameRequest {
    pub generation: u64,
    pub path: PathBuf,
    pub bucket_ms: u64,
    pub max_width: u32,
    pub max_height: u32,
}

pub enum MediaJob {
    ProbeAndImport {
        path: PathBuf,
        proxy_config: ProxyConfig,
    },
    GenerateThumbnails {
        asset_id: String,
        path: PathBuf,
        duration_ms: u64,
    },
    AnalyzeAudio {
        asset_id: String,
        path: PathBuf,
        focus: BeatFocus,
    },
}

pub enum MediaEvent {
    ImportedAsset {
        path: PathBuf,
        probe: MediaProbe,
        proxy_path: Option<PathBuf>,
        waveform_peaks: Vec<f32>,
    },
    ImportFailed {
        path: PathBuf,
        error: String,
    },
    PreviewFrameReady {
        path: String,
        bucket_ms: u64,
        frame: DecodedFrame,
    },
    ThumbnailsReady {
        asset_id: String,
        frames: Vec<DecodedFrame>,
    },
    AudioAnalyzed {
        asset_id: String,
        analysis: AudioAnalysis,
    },
    AudioAnalysisFailed {
        error: String,
    },
}

pub struct MediaWorker {
    backend: Arc<Mutex<FfmpegCliBackend>>,
    job_tx: mpsc::Sender<MediaJob>,
    event_rx: mpsc::Receiver<MediaEvent>,
    latest_preview: Arc<Mutex<Option<PreviewFrameRequest>>>,
    preview_generation: Arc<AtomicU64>,
    preview_notify: Arc<(Mutex<bool>, std::sync::Condvar)>,
}

impl MediaWorker {
    pub fn new(ctx: egui::Context) -> Self {
        let backend = Arc::new(Mutex::new(FfmpegCliBackend::discover()));
        let (job_tx, job_rx) = mpsc::channel::<MediaJob>();
        let (event_tx, event_rx) = mpsc::channel::<MediaEvent>();
        let latest_preview: Arc<Mutex<Option<PreviewFrameRequest>>> = Arc::new(Mutex::new(None));
        let preview_generation = Arc::new(AtomicU64::new(0));
        let preview_notify = Arc::new((Mutex::new(false), std::sync::Condvar::new()));

        // General media worker thread (probe, proxy, thumbnails, beat analysis)
        {
            let backend = Arc::clone(&backend);
            let event_tx = event_tx.clone();
            let ctx = ctx.clone();
            std::thread::spawn(move || {
                while let Ok(job) = job_rx.recv() {
                    let b = backend.lock().unwrap().clone();
                    match job {
                        MediaJob::ProbeAndImport { path, proxy_config } => {
                            match b.probe_media(&path) {
                                Ok(probe) => {
                                    let mut proxy_path = None;
                                    if proxy_config.enabled
                                        && probe.width.is_some()
                                        && !probe.is_still_image
                                    {
                                        let out = proxies_dir()
                                            .join(format!("{}.mp4", uuid::Uuid::new_v4()));
                                        if b.generate_proxy(&path, &out, &proxy_config).is_ok() {
                                            proxy_path = Some(out);
                                        }
                                    }

                                    let mut waveform_peaks = Vec::new();
                                    if probe.has_audio {
                                        if let Ok(analysis) =
                                            analyze_with_fallback(&b, &path, BeatFocus::Bass)
                                        {
                                            waveform_peaks = analysis.waveform_peaks;
                                        }
                                    }

                                    let _ = event_tx.send(MediaEvent::ImportedAsset {
                                        path,
                                        probe,
                                        proxy_path,
                                        waveform_peaks,
                                    });
                                }
                                Err(error) => {
                                    let _ = event_tx.send(MediaEvent::ImportFailed { path, error });
                                }
                            }
                            ctx.request_repaint();
                        }
                        MediaJob::GenerateThumbnails {
                            asset_id,
                            path,
                            duration_ms,
                        } => {
                            if let Ok(frames) = b.generate_thumbnails(&path, duration_ms, 6, 48) {
                                let _ = event_tx.send(MediaEvent::ThumbnailsReady {
                                    asset_id,
                                    frames,
                                });
                                ctx.request_repaint();
                            }
                        }
                        MediaJob::AnalyzeAudio {
                            asset_id,
                            path,
                            focus,
                        } => {
                            match analyze_with_fallback(&b, &path, focus) {
                                Ok(analysis) => {
                                    let _ = event_tx
                                        .send(MediaEvent::AudioAnalyzed { asset_id, analysis });
                                }
                                Err(error) => {
                                    let _ =
                                        event_tx.send(MediaEvent::AudioAnalysisFailed { error });
                                }
                            }
                            ctx.request_repaint();
                        }
                    }
                }
            });
        }

        // Dedicated preview frame extraction thread (latest-request-wins cancels stale scrubbing)
        {
            let backend = Arc::clone(&backend);
            let latest_preview = Arc::clone(&latest_preview);
            let preview_generation = Arc::clone(&preview_generation);
            let preview_notify = Arc::clone(&preview_notify);
            std::thread::spawn(move || loop {
                let req = {
                    let (lock, cvar) = &*preview_notify;
                    let mut ready = lock.lock().unwrap();
                    while !*ready {
                        ready = cvar.wait(ready).unwrap();
                    }
                    *ready = false;
                    latest_preview.lock().unwrap().take()
                };

                let Some(req) = req else {
                    continue;
                };

                if req.generation < preview_generation.load(Ordering::Relaxed) {
                    continue;
                }

                let b = backend.lock().unwrap().clone();
                if let Ok(frame) = b.extract_frame_rgba(
                    &req.path,
                    req.bucket_ms,
                    req.max_width,
                    req.max_height,
                ) {
                    if req.generation >= preview_generation.load(Ordering::Relaxed) {
                        let _ = event_tx.send(MediaEvent::PreviewFrameReady {
                            path: req.path.to_string_lossy().to_string(),
                            bucket_ms: req.bucket_ms,
                            frame,
                        });
                        ctx.request_repaint();
                    }
                }
            });
        }

        Self {
            backend,
            job_tx,
            event_rx,
            latest_preview,
            preview_generation,
            preview_notify,
        }
    }

    pub fn is_ffmpeg_available(&self) -> bool {
        self.backend.lock().unwrap().is_available()
    }

    pub fn backend_snapshot(&self) -> FfmpegCliBackend {
        self.backend.lock().unwrap().clone()
    }

    pub fn set_ffmpeg_dir(&self, dir: &Path) -> bool {
        self.backend.lock().unwrap().set_custom_dir(dir)
    }

    pub fn submit(&self, job: MediaJob) {
        let _ = self.job_tx.send(job);
    }

    pub fn request_preview_frame(&self, path: PathBuf, bucket_ms: u64, max_w: u32, max_h: u32) {
        let gen = self.preview_generation.fetch_add(1, Ordering::Relaxed) + 1;
        *self.latest_preview.lock().unwrap() = Some(PreviewFrameRequest {
            generation: gen,
            path,
            bucket_ms,
            max_width: max_w,
            max_height: max_h,
        });
        let (lock, cvar) = &*self.preview_notify;
        *lock.lock().unwrap() = true;
        cvar.notify_one();
    }

    pub fn poll_events(&self) -> Vec<MediaEvent> {
        let mut out = Vec::new();
        while let Ok(ev) = self.event_rx.try_recv() {
            out.push(ev);
        }
        out
    }
}

fn analyze_with_fallback(
    backend: &FfmpegCliBackend,
    path: &Path,
    focus: BeatFocus,
) -> Result<AudioAnalysis, String> {
    if let Ok(analysis) = analyze_audio(path, focus, 80) {
        return Ok(analysis);
    }
    let tmp_wav = std::env::temp_dir().join(format!("cutline_ana_{}.wav", uuid::Uuid::new_v4()));
    backend.extract_wav_for_analysis(path, &tmp_wav)?;
    let res = analyze_audio(&tmp_wav, focus, 80).map_err(|e| format!("Ошибка анализа аудио: {e}"));
    let _ = std::fs::remove_file(&tmp_wav);
    res
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn frame_cache_evicts_lru_entries() {
        let mut cache = FrameCache::new(4);
        for i in 0..6_u64 {
            cache.insert(
                "clip.mp4".to_string(),
                i * 100,
                DecodedFrame {
                    width: 2,
                    height: 2,
                    rgba: vec![0; 16],
                },
            );
        }
        assert!(cache.get("clip.mp4", 0).is_none());
        assert!(cache.get("clip.mp4", 100).is_none());
        assert!(cache.get("clip.mp4", 500).is_some());
    }

    #[test]
    fn parse_ffprobe_rate_handles_fractions() {
        assert!((parse_ffprobe_rate("30000/1001").unwrap() - 29.97).abs() < 0.01);
        assert_eq!(parse_ffprobe_rate("60/1"), Some(60.0));
        assert_eq!(parse_ffprobe_rate("0/0"), None);
    }
}
