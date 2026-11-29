use std::time::{SystemTime, UNIX_EPOCH};

use uuid::Uuid;

use crate::error::CoreError;
use crate::models::{
    BeatTrackState, ExportConfig, Project, ProjectMeta, ProxyConfig, Resolution, Track, TrackKind,
    VideoCodec, MAX_DIMENSION, MAX_FPS, MIN_DIMENSION, MIN_FPS,
};

/// Returns the version of the `cutline-core` crate.
pub fn core_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

/// Validates a single video resolution dimension (range and parity).
fn validate_dimension(dimension: &'static str, value: u32) -> Result<(), CoreError> {
    if !(MIN_DIMENSION..=MAX_DIMENSION).contains(&value) {
        return Err(CoreError::ResolutionOutOfRange {
            dimension,
            value,
            min: MIN_DIMENSION,
            max: MAX_DIMENSION,
        });
    }
    if !value.is_multiple_of(2) {
        return Err(CoreError::OddResolutionDimension { dimension, value });
    }
    Ok(())
}

/// Validates proxy settings independently from full project validation.
pub fn validate_proxy_config(proxy: &ProxyConfig) -> Result<(), CoreError> {
    if let Some(limit) = proxy.fps_limit {
        if !(MIN_FPS..=MAX_FPS).contains(&limit) {
            return Err(CoreError::InvalidProxyFpsLimit {
                value: limit,
                min: MIN_FPS,
                max: MAX_FPS,
            });
        }
    }

    if proxy.keyframe_interval_ms == 0 {
        return Err(CoreError::InvalidKeyframeInterval {
            value: proxy.keyframe_interval_ms,
        });
    }

    Ok(())
}

/// Validates project resolution, FPS, name, and proxy settings.
pub fn validate_project_params(
    name: &str,
    resolution: Resolution,
    fps: u32,
    proxy: &ProxyConfig,
) -> Result<(), CoreError> {
    if name.trim().is_empty() {
        return Err(CoreError::EmptyProjectName);
    }
    validate_dimension("width", resolution.width)?;
    validate_dimension("height", resolution.height)?;

    if !(MIN_FPS..=MAX_FPS).contains(&fps) {
        return Err(CoreError::InvalidFps {
            value: fps,
            min: MIN_FPS,
            max: MAX_FPS,
        });
    }

    validate_proxy_config(proxy)
}

/// Returns current UNIX epoch time in milliseconds.
pub(crate) fn now_epoch_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// Validates inputs and constructs a new [`Project`] with default video/audio tracks.
pub fn create_project(
    name: impl Into<String>,
    resolution: Resolution,
    fps: u32,
    proxy: ProxyConfig,
) -> Result<Project, CoreError> {
    let raw_name = name.into();
    validate_project_params(&raw_name, resolution, fps, &proxy)?;

    let trimmed_name = raw_name.trim().to_string();
    let timestamp_ms = now_epoch_ms();

    Ok(Project {
        meta: ProjectMeta {
            id: Uuid::new_v4().to_string(),
            name: trimmed_name,
            resolution,
            fps,
            proxy,
            created_at_ms: timestamp_ms,
            updated_at_ms: timestamp_ms,
        },
        export_defaults: ExportConfig::default(),
        assets: Vec::new(),
        segments: Vec::new(),
        tracks: vec![
            Track {
                id: Uuid::new_v4().to_string(),
                kind: TrackKind::Video,
                name: "Video 1".to_string(),
                muted: false,
                locked: false,
                clips: Vec::new(),
            },
            Track {
                id: Uuid::new_v4().to_string(),
                kind: TrackKind::Audio,
                name: "Audio 1".to_string(),
                muted: false,
                locked: false,
                clips: Vec::new(),
            },
        ],
        beats: BeatTrackState::default(),
        work_area: None,
    })
}

/// Calculates a recommended export video bitrate in kbps for the given resolution, FPS, and codec.
///
/// Reference baseline: 1920x1080 @ 30fps H.264 = 10,000 kbps, scaled by pixel count,
/// sublinearly by frame rate (`(fps / 30)^0.75`), and reduced by 30% for H.265.
pub fn recommended_bitrate_kbps(resolution: Resolution, fps: u32, codec: VideoCodec) -> u32 {
    const BASE_1080P_30_KBPS: f64 = 10_000.0;
    const BASE_PIXELS: f64 = 1920.0 * 1080.0;
    const MIN_BITRATE_KBPS: u32 = 1_000;

    let pixels = (resolution.width.max(1) as f64) * (resolution.height.max(1) as f64);
    let safe_fps = fps.max(1) as f64;

    let resolution_factor = pixels / BASE_PIXELS;
    let fps_factor = (safe_fps / 30.0).powf(0.75);
    let codec_factor = match codec {
        VideoCodec::H264 => 1.0,
        VideoCodec::H265 => 0.70,
    };

    let raw_kbps = BASE_1080P_30_KBPS * resolution_factor * fps_factor * codec_factor;
    let rounded = ((raw_kbps / 100.0).round() as u32) * 100;
    rounded.max(MIN_BITRATE_KBPS)
}

/// Serializes a [`Project`] into pretty-printed JSON.
pub fn serialize_project(project: &Project) -> Result<String, CoreError> {
    serde_json::to_string_pretty(project).map_err(|err| CoreError::Serialization(err.to_string()))
}

/// Deserializes a [`Project`] from JSON and validates its metadata.
pub fn deserialize_project(json: &str) -> Result<Project, CoreError> {
    let project: Project =
        serde_json::from_str(json).map_err(|err| CoreError::Serialization(err.to_string()))?;
    validate_project_params(
        &project.meta.name,
        project.meta.resolution,
        project.meta.fps,
        &project.meta.proxy,
    )?;
    Ok(project)
}
