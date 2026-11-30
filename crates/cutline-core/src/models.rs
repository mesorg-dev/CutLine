use std::collections::BTreeMap;

use cutline_audio::{filter_beats, BeatMarker};
use serde::{Deserialize, Serialize};

use crate::keyframes::KeyframeTrack;
use crate::speed::{compute_ramp_duration_ms, SpeedPoint};

pub const MIN_DIMENSION: u32 = 256;
pub const MAX_DIMENSION: u32 = 4096;
pub const MIN_FPS: u32 = 15;
pub const MAX_FPS: u32 = 120;
pub const DEFAULT_PROXY_KEYFRAME_INTERVAL_MS: u32 = 500;
pub const DEFAULT_AUDIO_BITRATE_KBPS: u32 = 192;
pub const MIN_CLIP_SPEED: f32 = 0.1;
pub const MAX_CLIP_SPEED: f32 = 8.0;
pub const MIN_EDIT_CLIP_SPEED: f32 = 0.25;
pub const MAX_EDIT_CLIP_SPEED: f32 = 4.0;
pub const DEFAULT_BEAT_SENSITIVITY: f32 = 0.55;
pub const DEFAULT_BEAT_MIN_INTERVAL_MS: u64 = 180;
pub const MIN_TRANSFORM_OFFSET: f32 = -2.0;
pub const MAX_TRANSFORM_OFFSET: f32 = 2.0;
pub const MIN_TRANSFORM_SCALE: f32 = 0.1;
pub const MAX_TRANSFORM_SCALE: f32 = 5.0;
pub const MIN_TRANSFORM_ROTATION_DEG: f32 = -360.0;
pub const MAX_TRANSFORM_ROTATION_DEG: f32 = 360.0;
pub const MIN_TRANSFORM_OPACITY: f32 = 0.0;
pub const MAX_TRANSFORM_OPACITY: f32 = 1.0;

/// Video frame dimensions in pixels.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct Resolution {
    pub width: u32,
    pub height: u32,
}

impl Resolution {
    /// Creates a new [`Resolution`] with explicit width and height.
    pub const fn new(width: u32, height: u32) -> Self {
        Self { width, height }
    }

    /// Converts a [`ResolutionPreset`] into concrete pixel dimensions.
    pub const fn from_preset(preset: ResolutionPreset) -> Self {
        preset.to_resolution()
    }
}

impl From<ResolutionPreset> for Resolution {
    fn from(preset: ResolutionPreset) -> Self {
        preset.to_resolution()
    }
}

/// Standard resolution presets plus custom dimensions.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ResolutionPreset {
    /// 1080x1920 (9:16)
    Vertical1080,
    /// 1080x1080 (1:1)
    Square1080,
    /// 1920x1080 (16:9)
    Landscape1080,
    /// 720x1280 (9:16)
    Vertical720,
    /// Custom width and height
    Custom(u32, u32),
}

impl ResolutionPreset {
    /// Built-in non-custom presets in display order.
    pub const STANDARD_PRESETS: [Self; 4] = [
        Self::Vertical1080,
        Self::Square1080,
        Self::Landscape1080,
        Self::Vertical720,
    ];

    /// Converts the preset into concrete pixel dimensions.
    pub const fn to_resolution(self) -> Resolution {
        match self {
            Self::Vertical1080 => Resolution::new(1080, 1920),
            Self::Square1080 => Resolution::new(1080, 1080),
            Self::Landscape1080 => Resolution::new(1920, 1080),
            Self::Vertical720 => Resolution::new(720, 1280),
            Self::Custom(w, h) => Resolution::new(w, h),
        }
    }

    /// Stable machine-readable identifier for standard presets.
    pub const fn id(self) -> &'static str {
        match self {
            Self::Vertical1080 => "vertical_1080",
            Self::Square1080 => "square_1080",
            Self::Landscape1080 => "landscape_1080",
            Self::Vertical720 => "vertical_720",
            Self::Custom(_, _) => "custom",
        }
    }

    /// Human-readable label for UI display.
    pub const fn label(self) -> &'static str {
        match self {
            Self::Vertical1080 => "1080p 9:16",
            Self::Square1080 => "1080p 1:1",
            Self::Landscape1080 => "1080p 16:9",
            Self::Vertical720 => "720p 9:16",
            Self::Custom(_, _) => "Custom",
        }
    }

    /// Aspect ratio label for UI chips and metadata.
    pub const fn aspect_ratio(self) -> &'static str {
        match self {
            Self::Vertical1080 | Self::Vertical720 => "9:16",
            Self::Square1080 => "1:1",
            Self::Landscape1080 => "16:9",
            Self::Custom(_, _) => "Custom",
        }
    }
}

/// Metadata describing a built-in resolution preset.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ResolutionPresetSpec {
    pub id: String,
    pub label: String,
    pub aspect_ratio: String,
    pub resolution: Resolution,
}

impl ResolutionPresetSpec {
    /// Returns all built-in resolution preset descriptors.
    pub fn built_in() -> Vec<Self> {
        ResolutionPreset::STANDARD_PRESETS
            .iter()
            .map(|&preset| Self {
                id: preset.id().to_string(),
                label: preset.label().to_string(),
                aspect_ratio: preset.aspect_ratio().to_string(),
                resolution: preset.to_resolution(),
            })
            .collect()
    }
}

/// Target vertical/short-edge resolution for generated editing proxies.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ProxyResolution {
    P360,
    P540,
    P720,
}

/// Encoding quality preset for editing proxies.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ProxyQuality {
    Low,
    Medium,
    High,
}

/// Editing proxy configuration stored per project.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProxyConfig {
    pub enabled: bool,
    pub resolution_preset: ProxyResolution,
    pub fps_limit: Option<u32>,
    pub keyframe_interval_ms: u32,
    pub quality: ProxyQuality,
}

impl Default for ProxyConfig {
    fn default() -> Self {
        Self {
            enabled: true,
            resolution_preset: ProxyResolution::P540,
            fps_limit: None,
            keyframe_interval_ms: DEFAULT_PROXY_KEYFRAME_INTERVAL_MS,
            quality: ProxyQuality::Medium,
        }
    }
}

/// Container format used during export.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ExportFormat {
    Mp4,
    Mkv,
}

/// Video codec used during export.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum VideoCodec {
    H264,
    H265,
}

/// Bitrate selection mode used during export.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum BitrateMode {
    Auto,
    ManualKbps(u32),
}

/// Default export settings associated with a project.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExportConfig {
    pub format: ExportFormat,
    pub codec: VideoCodec,
    pub bitrate_mode: BitrateMode,
    pub audio_bitrate_kbps: u32,
}

impl Default for ExportConfig {
    fn default() -> Self {
        Self {
            format: ExportFormat::Mp4,
            codec: VideoCodec::H264,
            bitrate_mode: BitrateMode::Auto,
            audio_bitrate_kbps: DEFAULT_AUDIO_BITRATE_KBPS,
        }
    }
}

/// Persistent project metadata.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectMeta {
    pub id: String,
    pub name: String,
    pub resolution: Resolution,
    pub fps: u32,
    pub proxy: ProxyConfig,
    pub created_at_ms: u64,
    pub updated_at_ms: u64,
}

/// Media category for imported project assets.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum MediaKind {
    Video,
    Audio,
}

/// Imported source media asset registered in a project.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct MediaAsset {
    pub id: String,
    pub kind: MediaKind,
    pub display_name: String,
    pub source_path: String,
    pub proxy_path: Option<String>,
    pub duration_ms: u64,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub fps: Option<f32>,
    #[serde(default)]
    pub waveform_peaks: Vec<f32>,
    #[serde(default)]
    pub is_still_image: bool,
}

/// Named sub-clip slice carved from a longer source asset (used by Slicer).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ClipSegment {
    pub id: String,
    pub asset_id: String,
    pub name: String,
    pub source_in_ms: u64,
    pub source_out_ms: u64,
}

/// Timeline track category.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum TrackKind {
    Video,
    Audio,
}

/// Effect instance attached to a clip (prepared for shader pipeline).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EffectInstance {
    pub id: String,
    pub effect_id: String,
    pub enabled: bool,
    #[serde(default)]
    pub params: BTreeMap<String, f32>,
}

/// Incoming transition attached to a clip (prepared for shader pipeline).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TransitionRef {
    pub transition_id: String,
    pub duration_ms: u64,
    #[serde(default)]
    pub params: BTreeMap<String, f32>,
}

/// Spatial transform and opacity attached to a timeline clip.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct ClipTransform {
    #[serde(default)]
    pub offset_x: f32,
    #[serde(default)]
    pub offset_y: f32,
    #[serde(default = "default_transform_scale")]
    pub scale: f32,
    #[serde(default)]
    pub rotation_deg: f32,
    #[serde(default = "default_transform_opacity")]
    pub opacity: f32,
}

const fn default_transform_scale() -> f32 {
    1.0
}

const fn default_transform_opacity() -> f32 {
    1.0
}

impl Default for ClipTransform {
    fn default() -> Self {
        Self {
            offset_x: 0.0,
            offset_y: 0.0,
            scale: 1.0,
            rotation_deg: 0.0,
            opacity: 1.0,
        }
    }
}

impl ClipTransform {
    /// Returns true if all fields match the identity transform within floating-point tolerance.
    pub fn is_identity(&self) -> bool {
        const EPS: f32 = 1e-4;
        self.offset_x.abs() < EPS
            && self.offset_y.abs() < EPS
            && (self.scale - 1.0).abs() < EPS
            && self.rotation_deg.abs() < EPS
            && (self.opacity - 1.0).abs() < EPS
    }

    /// Clamps finite fields to supported editor bounds; returns `None` if any field is non-finite.
    pub fn try_clamp(self) -> Option<Self> {
        if !self.offset_x.is_finite()
            || !self.offset_y.is_finite()
            || !self.scale.is_finite()
            || !self.rotation_deg.is_finite()
            || !self.opacity.is_finite()
        {
            return None;
        }
        Some(Self {
            offset_x: self.offset_x.clamp(MIN_TRANSFORM_OFFSET, MAX_TRANSFORM_OFFSET),
            offset_y: self.offset_y.clamp(MIN_TRANSFORM_OFFSET, MAX_TRANSFORM_OFFSET),
            scale: self.scale.clamp(MIN_TRANSFORM_SCALE, MAX_TRANSFORM_SCALE),
            rotation_deg: self
                .rotation_deg
                .clamp(MIN_TRANSFORM_ROTATION_DEG, MAX_TRANSFORM_ROTATION_DEG),
            opacity: self
                .opacity
                .clamp(MIN_TRANSFORM_OPACITY, MAX_TRANSFORM_OPACITY),
        })
    }
}

/// Placed clip on a timeline track.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TimelineClip {
    pub id: String,
    pub asset_id: String,
    pub timeline_start_ms: u64,
    pub source_in_ms: u64,
    pub source_out_ms: u64,
    #[serde(default = "default_clip_speed")]
    pub speed: f32,
    #[serde(default)]
    pub speed_ramp: Option<Vec<SpeedPoint>>,
    #[serde(default)]
    pub reversed: bool,
    #[serde(default)]
    pub transition_in: Option<TransitionRef>,
    #[serde(default)]
    pub effects: Vec<EffectInstance>,
    #[serde(default)]
    pub transform: ClipTransform,
    #[serde(default)]
    pub keyframes: Vec<KeyframeTrack>,
}

const fn default_clip_speed() -> f32 {
    1.0
}

impl TimelineClip {
    /// Returns the playback duration of this clip on the timeline in milliseconds.
    pub fn timeline_duration_ms(&self) -> u64 {
        let source_span = self.source_out_ms.saturating_sub(self.source_in_ms);
        compute_ramp_duration_ms(source_span, self.speed, self.speed_ramp.as_deref())
    }

    /// Returns the exclusive timeline end timestamp (`timeline_start_ms + timeline_duration_ms`).
    pub fn timeline_end_ms(&self) -> u64 {
        self.timeline_start_ms
            .saturating_add(self.timeline_duration_ms())
    }
}

/// Ordered track holding non-overlapping clips.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Track {
    pub id: String,
    pub kind: TrackKind,
    pub name: String,
    #[serde(default)]
    pub muted: bool,
    #[serde(default)]
    pub locked: bool,
    #[serde(default)]
    pub clips: Vec<TimelineClip>,
}

/// Stored beat detection candidates and active filter parameters.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct BeatTrackState {
    #[serde(default)]
    pub source_asset_id: Option<String>,
    #[serde(default)]
    pub estimated_bpm: Option<f32>,
    #[serde(default = "default_beat_sensitivity")]
    pub sensitivity: f32,
    #[serde(default = "default_beat_min_interval_ms")]
    pub min_interval_ms: u64,
    #[serde(default)]
    pub raw_beats: Vec<BeatMarker>,
}

const fn default_beat_sensitivity() -> f32 {
    DEFAULT_BEAT_SENSITIVITY
}

const fn default_beat_min_interval_ms() -> u64 {
    DEFAULT_BEAT_MIN_INTERVAL_MS
}

impl Default for BeatTrackState {
    fn default() -> Self {
        Self {
            source_asset_id: None,
            estimated_bpm: None,
            sensitivity: DEFAULT_BEAT_SENSITIVITY,
            min_interval_ms: DEFAULT_BEAT_MIN_INTERVAL_MS,
            raw_beats: Vec::new(),
        }
    }
}

impl BeatTrackState {
    /// Returns beat markers filtered by current sensitivity and minimum spacing.
    pub fn active_beats(&self) -> Vec<BeatMarker> {
        filter_beats(&self.raw_beats, self.sensitivity, self.min_interval_ms)
    }
}

/// Selected loop/pre-render range on the timeline.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorkArea {
    pub start_ms: u64,
    pub end_ms: u64,
}

/// Root Cutline project document.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Project {
    pub meta: ProjectMeta,
    pub export_defaults: ExportConfig,
    #[serde(default)]
    pub assets: Vec<MediaAsset>,
    #[serde(default)]
    pub segments: Vec<ClipSegment>,
    #[serde(default)]
    pub tracks: Vec<Track>,
    #[serde(default)]
    pub beats: BeatTrackState,
    #[serde(default)]
    pub work_area: Option<WorkArea>,
}
