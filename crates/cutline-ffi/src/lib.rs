use std::collections::{BTreeMap, HashMap};
use std::path::Path;
use std::sync::{Arc, Mutex};

use cutline_audio::{analyze_audio, AudioAnalysis, AudioError, BeatFocus, BeatMarker};
use cutline_core::{
    add_clip_effect as core_add_clip_effect, add_clip_to_track,
    add_media_asset as core_add_media_asset, add_segment as core_add_segment,
    add_segment_to_timeline as core_add_segment_to_timeline, add_track as core_add_track,
    apply_speed_preset as core_apply_speed_preset,
    clear_clip_transition_in as core_clear_clip_transition_in,
    clear_work_area as core_clear_work_area, core_version as core_crate_version, create_project,
    delete_clip as core_delete_clip, delete_keyframe as core_delete_keyframe,
    delete_segment as core_delete_segment, delete_track as core_delete_track, deserialize_project,
    duplicate_clip as core_duplicate_clip, evaluate_clip_at as core_evaluate_clip_at,
    insert_freeze_frame as core_insert_freeze_frame,
    map_clip_timeline_to_source_ms as core_map_clip_timeline_to_source_ms,
    move_clip as core_move_clip, parse_catalog_index, parse_effect_manifest,
    recommended_bitrate_kbps, remove_clip_effect as core_remove_clip_effect,
    reset_clip_transform as core_reset_clip_transform, serialize_project,
    set_asset_proxy_path as core_set_asset_proxy_path,
    set_asset_waveform_peaks as core_set_waveform,
    set_clip_effect_param as core_set_clip_effect_param,
    set_clip_reversed as core_set_clip_reversed, set_clip_speed as core_set_clip_speed,
    set_clip_speed_ramp as core_set_clip_speed_ramp,
    set_clip_transform as core_set_clip_transform,
    set_clip_transition_in as core_set_clip_transition_in,
    set_keyframe_easing as core_set_keyframe_easing, set_work_area as core_set_work_area,
    split_clip as core_split_clip, toggle_clip_effect as core_toggle_clip_effect,
    toggle_track_mute as core_toggle_track_mute, total_timeline_duration_ms,
    trim_clip as core_trim_clip, update_proxy_config as core_update_proxy_config,
    upsert_keyframe as core_upsert_keyframe, BitrateMode, CatalogEntry, CatalogIndex, ClipSegment,
    ClipTransform, CoreError, EasingCurve, EditFeedback, EffectInstance, EffectKind,
    EffectManifest, EffectParamSpec, EvaluatedClipState, ExportConfig, ExportFormat, Keyframe,
    KeyframeTrack, MediaAsset, MediaKind, Project, ProjectHistory, ProxyConfig, ProxyQuality,
    ProxyResolution, Resolution, ResolutionPresetSpec, SpeedPoint, SpeedPreset, TimelineClip,
    Track, TrackKind, TransitionRef, TrimEdge, VideoCodec, WorkArea,
};

uniffi::setup_scaffolding!();

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiError {
    #[error("{reason}")]
    Validation { reason: String },
    #[error("{reason}")]
    Serialization { reason: String },
    #[error("{reason}")]
    Audio { reason: String },
}

impl From<CoreError> for FfiError {
    fn from(err: CoreError) -> Self {
        match err {
            CoreError::Serialization(reason) => Self::Serialization { reason },
            other => Self::Validation {
                reason: other.to_string(),
            },
        }
    }
}

impl From<AudioError> for FfiError {
    fn from(err: AudioError) -> Self {
        Self::Audio {
            reason: err.to_string(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiProxyResolution {
    P360,
    P540,
    P720,
}

impl From<FfiProxyResolution> for ProxyResolution {
    fn from(value: FfiProxyResolution) -> Self {
        match value {
            FfiProxyResolution::P360 => Self::P360,
            FfiProxyResolution::P540 => Self::P540,
            FfiProxyResolution::P720 => Self::P720,
        }
    }
}

impl From<ProxyResolution> for FfiProxyResolution {
    fn from(value: ProxyResolution) -> Self {
        match value {
            ProxyResolution::P360 => Self::P360,
            ProxyResolution::P540 => Self::P540,
            ProxyResolution::P720 => Self::P720,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiProxyQuality {
    Low,
    Medium,
    High,
}

impl From<FfiProxyQuality> for ProxyQuality {
    fn from(value: FfiProxyQuality) -> Self {
        match value {
            FfiProxyQuality::Low => Self::Low,
            FfiProxyQuality::Medium => Self::Medium,
            FfiProxyQuality::High => Self::High,
        }
    }
}

impl From<ProxyQuality> for FfiProxyQuality {
    fn from(value: ProxyQuality) -> Self {
        match value {
            ProxyQuality::Low => Self::Low,
            ProxyQuality::Medium => Self::Medium,
            ProxyQuality::High => Self::High,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiVideoCodec {
    H264,
    H265,
}

impl From<FfiVideoCodec> for VideoCodec {
    fn from(value: FfiVideoCodec) -> Self {
        match value {
            FfiVideoCodec::H264 => Self::H264,
            FfiVideoCodec::H265 => Self::H265,
        }
    }
}

impl From<VideoCodec> for FfiVideoCodec {
    fn from(value: VideoCodec) -> Self {
        match value {
            VideoCodec::H264 => Self::H264,
            VideoCodec::H265 => Self::H265,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiExportFormat {
    Mp4,
    Mkv,
}

impl From<FfiExportFormat> for ExportFormat {
    fn from(value: FfiExportFormat) -> Self {
        match value {
            FfiExportFormat::Mp4 => Self::Mp4,
            FfiExportFormat::Mkv => Self::Mkv,
        }
    }
}

impl From<ExportFormat> for FfiExportFormat {
    fn from(value: ExportFormat) -> Self {
        match value {
            ExportFormat::Mp4 => Self::Mp4,
            ExportFormat::Mkv => Self::Mkv,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct FfiExportConfig {
    pub format: FfiExportFormat,
    pub codec: FfiVideoCodec,
    pub manual_bitrate_kbps: Option<u32>,
    pub audio_bitrate_kbps: u32,
}

impl From<ExportConfig> for FfiExportConfig {
    fn from(value: ExportConfig) -> Self {
        Self {
            format: value.format.into(),
            codec: value.codec.into(),
            manual_bitrate_kbps: match value.bitrate_mode {
                BitrateMode::Auto => None,
                BitrateMode::ManualKbps(kbps) => Some(kbps),
            },
            audio_bitrate_kbps: value.audio_bitrate_kbps,
        }
    }
}

impl From<FfiExportConfig> for ExportConfig {
    fn from(value: FfiExportConfig) -> Self {
        Self {
            format: value.format.into(),
            codec: value.codec.into(),
            bitrate_mode: match value.manual_bitrate_kbps {
                None => BitrateMode::Auto,
                Some(kbps) => BitrateMode::ManualKbps(kbps.max(500)),
            },
            audio_bitrate_kbps: value.audio_bitrate_kbps.max(64),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiBeatFocus {
    Bass,
    All,
}

impl From<FfiBeatFocus> for BeatFocus {
    fn from(value: FfiBeatFocus) -> Self {
        match value {
            FfiBeatFocus::Bass => Self::Bass,
            FfiBeatFocus::All => Self::All,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiMediaKind {
    Video,
    Audio,
}

impl From<FfiMediaKind> for MediaKind {
    fn from(value: FfiMediaKind) -> Self {
        match value {
            FfiMediaKind::Video => Self::Video,
            FfiMediaKind::Audio => Self::Audio,
        }
    }
}

impl From<MediaKind> for FfiMediaKind {
    fn from(value: MediaKind) -> Self {
        match value {
            MediaKind::Video => Self::Video,
            MediaKind::Audio => Self::Audio,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiTrackKind {
    Video,
    Audio,
}

impl From<FfiTrackKind> for TrackKind {
    fn from(value: FfiTrackKind) -> Self {
        match value {
            FfiTrackKind::Video => Self::Video,
            FfiTrackKind::Audio => Self::Audio,
        }
    }
}

impl From<TrackKind> for FfiTrackKind {
    fn from(value: TrackKind) -> Self {
        match value {
            TrackKind::Video => Self::Video,
            TrackKind::Audio => Self::Audio,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiTrimEdge {
    Start,
    End,
}

impl From<FfiTrimEdge> for TrimEdge {
    fn from(value: FfiTrimEdge) -> Self {
        match value {
            FfiTrimEdge::Start => Self::Start,
            FfiTrimEdge::End => Self::End,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct FfiProxyConfig {
    pub enabled: bool,
    pub resolution_preset: FfiProxyResolution,
    pub fps_limit: Option<u32>,
    pub keyframe_interval_ms: u32,
    pub quality: FfiProxyQuality,
}

impl From<FfiProxyConfig> for ProxyConfig {
    fn from(value: FfiProxyConfig) -> Self {
        Self {
            enabled: value.enabled,
            resolution_preset: value.resolution_preset.into(),
            fps_limit: value.fps_limit,
            keyframe_interval_ms: value.keyframe_interval_ms,
            quality: value.quality.into(),
        }
    }
}

impl From<ProxyConfig> for FfiProxyConfig {
    fn from(value: ProxyConfig) -> Self {
        Self {
            enabled: value.enabled,
            resolution_preset: value.resolution_preset.into(),
            fps_limit: value.fps_limit,
            keyframe_interval_ms: value.keyframe_interval_ms,
            quality: value.quality.into(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ResolutionPresetInfo {
    pub id: String,
    pub label: String,
    pub aspect_ratio: String,
    pub width: u32,
    pub height: u32,
}

impl From<ResolutionPresetSpec> for ResolutionPresetInfo {
    fn from(spec: ResolutionPresetSpec) -> Self {
        Self {
            id: spec.id,
            label: spec.label,
            aspect_ratio: spec.aspect_ratio,
            width: spec.resolution.width,
            height: spec.resolution.height,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiProjectMeta {
    pub id: String,
    pub name: String,
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub proxy: FfiProxyConfig,
    pub created_at_ms: u64,
    pub updated_at_ms: u64,
}

impl From<&Project> for FfiProjectMeta {
    fn from(project: &Project) -> Self {
        Self {
            id: project.meta.id.clone(),
            name: project.meta.name.clone(),
            width: project.meta.resolution.width,
            height: project.meta.resolution.height,
            fps: project.meta.fps,
            proxy: project.meta.proxy.into(),
            created_at_ms: project.meta.created_at_ms,
            updated_at_ms: project.meta.updated_at_ms,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct FfiBeatMarker {
    pub time_ms: u64,
    pub strength: f32,
}

impl From<BeatMarker> for FfiBeatMarker {
    fn from(value: BeatMarker) -> Self {
        Self {
            time_ms: value.time_ms,
            strength: value.strength,
        }
    }
}

impl From<FfiBeatMarker> for BeatMarker {
    fn from(value: FfiBeatMarker) -> Self {
        Self {
            time_ms: value.time_ms,
            strength: value.strength,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiAudioAnalysis {
    pub duration_ms: u64,
    pub sample_rate: u32,
    pub estimated_bpm: Option<f32>,
    pub waveform_peaks: Vec<f32>,
    pub raw_beats: Vec<FfiBeatMarker>,
}

impl From<AudioAnalysis> for FfiAudioAnalysis {
    fn from(value: AudioAnalysis) -> Self {
        Self {
            duration_ms: value.duration_ms,
            sample_rate: value.sample_rate,
            estimated_bpm: value.estimated_bpm,
            waveform_peaks: value.waveform_peaks,
            raw_beats: value.raw_beats.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiMediaAsset {
    pub id: String,
    pub kind: FfiMediaKind,
    pub display_name: String,
    pub source_path: String,
    pub proxy_path: Option<String>,
    pub duration_ms: u64,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub fps: Option<f32>,
    pub waveform_peaks: Vec<f32>,
    pub is_still_image: bool,
}

impl From<&MediaAsset> for FfiMediaAsset {
    fn from(asset: &MediaAsset) -> Self {
        Self {
            id: asset.id.clone(),
            kind: asset.kind.into(),
            display_name: asset.display_name.clone(),
            source_path: asset.source_path.clone(),
            proxy_path: asset.proxy_path.clone(),
            duration_ms: asset.duration_ms,
            width: asset.width,
            height: asset.height,
            fps: asset.fps,
            waveform_peaks: asset.waveform_peaks.clone(),
            is_still_image: asset.is_still_image,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiEffectKind {
    Effect,
    Transition,
}

impl From<EffectKind> for FfiEffectKind {
    fn from(value: EffectKind) -> Self {
        match value {
            EffectKind::Effect => Self::Effect,
            EffectKind::Transition => Self::Transition,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiEffectParamSpec {
    pub key: String,
    pub label: String,
    pub default_value: f32,
    pub min_value: f32,
    pub max_value: f32,
    pub step: f32,
}

impl From<EffectParamSpec> for FfiEffectParamSpec {
    fn from(value: EffectParamSpec) -> Self {
        Self {
            key: value.key,
            label: value.label,
            default_value: value.default,
            min_value: value.min,
            max_value: value.max,
            step: value.step,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiEffectManifest {
    pub id: String,
    pub name: String,
    pub kind: FfiEffectKind,
    pub version: String,
    pub category: String,
    pub description: String,
    pub shader_glsl: String,
    pub shader_wgsl: String,
    pub params: Vec<FfiEffectParamSpec>,
}

impl From<EffectManifest> for FfiEffectManifest {
    fn from(value: EffectManifest) -> Self {
        Self {
            id: value.id,
            name: value.name,
            kind: value.kind.into(),
            version: value.version,
            category: value.category,
            description: value.description,
            shader_glsl: value.shader_glsl,
            shader_wgsl: value.shader_wgsl,
            params: value.params.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiCatalogEntry {
    pub id: String,
    pub name: String,
    pub kind: FfiEffectKind,
    pub description: String,
    pub version: String,
    pub size_bytes: u64,
    pub files: Vec<String>,
    pub category: String,
}

impl From<CatalogEntry> for FfiCatalogEntry {
    fn from(value: CatalogEntry) -> Self {
        Self {
            id: value.id,
            name: value.name,
            kind: value.kind.into(),
            description: value.description,
            version: value.version,
            size_bytes: value.size_bytes,
            files: value.files,
            category: value.category,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiCatalogIndex {
    pub schema_version: u32,
    pub packages: Vec<FfiCatalogEntry>,
}

impl From<CatalogIndex> for FfiCatalogIndex {
    fn from(value: CatalogIndex) -> Self {
        Self {
            schema_version: value.schema_version,
            packages: value.packages.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiEffectInstance {
    pub id: String,
    pub effect_id: String,
    pub enabled: bool,
    pub params: HashMap<String, f32>,
}

impl From<&EffectInstance> for FfiEffectInstance {
    fn from(value: &EffectInstance) -> Self {
        Self {
            id: value.id.clone(),
            effect_id: value.effect_id.clone(),
            enabled: value.enabled,
            params: value
                .params
                .iter()
                .map(|(k, v)| (k.clone(), *v))
                .collect(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiTransitionRef {
    pub transition_id: String,
    pub duration_ms: u64,
    pub params: HashMap<String, f32>,
}

impl From<&TransitionRef> for FfiTransitionRef {
    fn from(value: &TransitionRef) -> Self {
        Self {
            transition_id: value.transition_id.clone(),
            duration_ms: value.duration_ms,
            params: value
                .params
                .iter()
                .map(|(k, v)| (k.clone(), *v))
                .collect(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct FfiClipTransform {
    pub offset_x: f32,
    pub offset_y: f32,
    pub scale: f32,
    pub rotation_deg: f32,
    pub opacity: f32,
}

impl From<ClipTransform> for FfiClipTransform {
    fn from(value: ClipTransform) -> Self {
        Self {
            offset_x: value.offset_x,
            offset_y: value.offset_y,
            scale: value.scale,
            rotation_deg: value.rotation_deg,
            opacity: value.opacity,
        }
    }
}

impl From<FfiClipTransform> for ClipTransform {
    fn from(value: FfiClipTransform) -> Self {
        Self {
            offset_x: value.offset_x,
            offset_y: value.offset_y,
            scale: value.scale,
            rotation_deg: value.rotation_deg,
            opacity: value.opacity,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, uniffi::Enum)]
pub enum FfiEasingCurve {
    Linear,
    EaseIn,
    EaseOut,
    EaseInOut,
    EaseOutExpo,
    EaseInExpo,
    Overshoot,
    CubicBezier { x1: f32, y1: f32, x2: f32, y2: f32 },
}

impl From<EasingCurve> for FfiEasingCurve {
    fn from(value: EasingCurve) -> Self {
        match value {
            EasingCurve::Linear => Self::Linear,
            EasingCurve::EaseIn => Self::EaseIn,
            EasingCurve::EaseOut => Self::EaseOut,
            EasingCurve::EaseInOut => Self::EaseInOut,
            EasingCurve::EaseOutExpo => Self::EaseOutExpo,
            EasingCurve::EaseInExpo => Self::EaseInExpo,
            EasingCurve::Overshoot => Self::Overshoot,
            EasingCurve::CubicBezier { x1, y1, x2, y2 } => Self::CubicBezier { x1, y1, x2, y2 },
        }
    }
}

impl From<FfiEasingCurve> for EasingCurve {
    fn from(value: FfiEasingCurve) -> Self {
        match value {
            FfiEasingCurve::Linear => Self::Linear,
            FfiEasingCurve::EaseIn => Self::EaseIn,
            FfiEasingCurve::EaseOut => Self::EaseOut,
            FfiEasingCurve::EaseInOut => Self::EaseInOut,
            FfiEasingCurve::EaseOutExpo => Self::EaseOutExpo,
            FfiEasingCurve::EaseInExpo => Self::EaseInExpo,
            FfiEasingCurve::Overshoot => Self::Overshoot,
            FfiEasingCurve::CubicBezier { x1, y1, x2, y2 } => Self::CubicBezier { x1, y1, x2, y2 },
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct FfiKeyframe {
    pub time_ms: u64,
    pub value: f32,
    pub easing: FfiEasingCurve,
}

impl From<&Keyframe> for FfiKeyframe {
    fn from(value: &Keyframe) -> Self {
        Self {
            time_ms: value.time_ms,
            value: value.value,
            easing: value.easing.into(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiKeyframeTrack {
    pub property: String,
    pub points: Vec<FfiKeyframe>,
}

impl From<&KeyframeTrack> for FfiKeyframeTrack {
    fn from(value: &KeyframeTrack) -> Self {
        Self {
            property: value.property.clone(),
            points: value.points.iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiEvaluatedClipState {
    pub transform: FfiClipTransform,
    pub effect_params: HashMap<String, f32>,
}

impl From<EvaluatedClipState> for FfiEvaluatedClipState {
    fn from(value: EvaluatedClipState) -> Self {
        Self {
            transform: value.transform.into(),
            effect_params: value.effect_params.into_iter().collect(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct FfiSpeedPoint {
    pub source_progress: f32,
    pub speed: f32,
}

impl From<&SpeedPoint> for FfiSpeedPoint {
    fn from(value: &SpeedPoint) -> Self {
        Self {
            source_progress: value.source_progress,
            speed: value.speed,
        }
    }
}

impl From<FfiSpeedPoint> for SpeedPoint {
    fn from(value: FfiSpeedPoint) -> Self {
        Self {
            source_progress: value.source_progress,
            speed: value.speed,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiSpeedPreset {
    Normal,
    Montage,
    Hero,
    Bullet,
    FlashIn,
    FlashOut,
}

impl From<FfiSpeedPreset> for SpeedPreset {
    fn from(value: FfiSpeedPreset) -> Self {
        match value {
            FfiSpeedPreset::Normal => Self::Normal,
            FfiSpeedPreset::Montage => Self::Montage,
            FfiSpeedPreset::Hero => Self::Hero,
            FfiSpeedPreset::Bullet => Self::Bullet,
            FfiSpeedPreset::FlashIn => Self::FlashIn,
            FfiSpeedPreset::FlashOut => Self::FlashOut,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiTimelineClip {
    pub id: String,
    pub asset_id: String,
    pub timeline_start_ms: u64,
    pub timeline_duration_ms: u64,
    pub source_in_ms: u64,
    pub source_out_ms: u64,
    pub speed: f32,
    pub speed_ramp: Option<Vec<FfiSpeedPoint>>,
    pub reversed: bool,
    pub transition_in: Option<FfiTransitionRef>,
    pub effects: Vec<FfiEffectInstance>,
    pub transform: FfiClipTransform,
    pub keyframes: Vec<FfiKeyframeTrack>,
}

impl From<&TimelineClip> for FfiTimelineClip {
    fn from(clip: &TimelineClip) -> Self {
        Self {
            id: clip.id.clone(),
            asset_id: clip.asset_id.clone(),
            timeline_start_ms: clip.timeline_start_ms,
            timeline_duration_ms: clip.timeline_duration_ms(),
            source_in_ms: clip.source_in_ms,
            source_out_ms: clip.source_out_ms,
            speed: clip.speed,
            speed_ramp: clip
                .speed_ramp
                .as_ref()
                .map(|pts| pts.iter().map(Into::into).collect()),
            reversed: clip.reversed,
            transition_in: clip.transition_in.as_ref().map(Into::into),
            effects: clip.effects.iter().map(Into::into).collect(),
            transform: clip.transform.into(),
            keyframes: clip.keyframes.iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiTrack {
    pub id: String,
    pub kind: FfiTrackKind,
    pub name: String,
    pub muted: bool,
    pub locked: bool,
    pub clips: Vec<FfiTimelineClip>,
}

impl From<&Track> for FfiTrack {
    fn from(track: &Track) -> Self {
        Self {
            id: track.id.clone(),
            kind: track.kind.into(),
            name: track.name.clone(),
            muted: track.muted,
            locked: track.locked,
            clips: track.clips.iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct FfiWorkArea {
    pub start_ms: u64,
    pub end_ms: u64,
}

impl From<WorkArea> for FfiWorkArea {
    fn from(value: WorkArea) -> Self {
        Self {
            start_ms: value.start_ms,
            end_ms: value.end_ms,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiClipSegment {
    pub id: String,
    pub asset_id: String,
    pub name: String,
    pub source_in_ms: u64,
    pub source_out_ms: u64,
}

impl From<&ClipSegment> for FfiClipSegment {
    fn from(seg: &ClipSegment) -> Self {
        Self {
            id: seg.id.clone(),
            asset_id: seg.asset_id.clone(),
            name: seg.name.clone(),
            source_in_ms: seg.source_in_ms,
            source_out_ms: seg.source_out_ms,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiTimelineSnapshot {
    pub meta: FfiProjectMeta,
    pub export_config: FfiExportConfig,
    pub assets: Vec<FfiMediaAsset>,
    pub segments: Vec<FfiClipSegment>,
    pub tracks: Vec<FfiTrack>,
    pub work_area: Option<FfiWorkArea>,
    pub timeline_revision: u64,
    pub active_beats: Vec<FfiBeatMarker>,
    pub beat_source_asset_id: Option<String>,
    pub can_undo: bool,
    pub can_redo: bool,
    pub beat_sensitivity: f32,
    pub beat_min_interval_ms: u64,
    pub estimated_bpm: Option<f32>,
    pub total_duration_ms: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct FfiEditFeedback {
    pub snapped: bool,
    pub snap_time_ms: Option<u64>,
    pub actual_start_ms: u64,
}

impl From<EditFeedback> for FfiEditFeedback {
    fn from(value: EditFeedback) -> Self {
        Self {
            snapped: value.snapped,
            snap_time_ms: value.snap_time_ms,
            actual_start_ms: value.actual_start_ms,
        }
    }
}

/// Returns the `cutline-core` crate version exposed to mobile/desktop clients.
#[uniffi::export]
pub fn core_version() -> String {
    core_crate_version().to_string()
}

/// Validates parameters and creates a serialized Cutline project JSON document.
#[uniffi::export]
pub fn create_project_json(
    name: String,
    width: u32,
    height: u32,
    fps: u32,
    proxy: FfiProxyConfig,
) -> Result<String, FfiError> {
    let project = create_project(name, Resolution::new(width, height), fps, proxy.into())?;
    Ok(serialize_project(&project)?)
}

/// Parses and validates a `.cutline.json` document into typed metadata for UI display.
#[uniffi::export]
pub fn parse_project_meta(project_json: String) -> Result<FfiProjectMeta, FfiError> {
    let project = deserialize_project(&project_json)?;
    Ok(FfiProjectMeta::from(&project))
}

/// Lists built-in project resolution presets defined in `cutline-core`.
#[uniffi::export]
pub fn list_project_presets() -> Vec<ResolutionPresetInfo> {
    ResolutionPresetSpec::built_in()
        .into_iter()
        .map(Into::into)
        .collect()
}

/// Calculates recommended export bitrate in kbps for the given dimensions, FPS, and codec.
#[uniffi::export]
pub fn calc_recommended_bitrate(
    width: u32,
    height: u32,
    fps: u32,
    codec: FfiVideoCodec,
) -> u32 {
    recommended_bitrate_kbps(Resolution::new(width, height), fps, codec.into())
}

/// Parses and validates an effect or transition `manifest.toml` string.
#[uniffi::export]
pub fn parse_effect_manifest_toml(toml_str: String) -> Result<FfiEffectManifest, FfiError> {
    let manifest = parse_effect_manifest(&toml_str)?;
    Ok(manifest.into())
}

/// Parses and validates a catalog `index.json` string.
#[uniffi::export]
pub fn parse_catalog_index_json(json_str: String) -> Result<FfiCatalogIndex, FfiError> {
    let index = parse_catalog_index(&json_str)?;
    Ok(index.into())
}

/// Decodes an audio file, extracts waveform peaks, and detects raw beat candidates.
#[uniffi::export]
pub fn analyze_audio_file(
    path: String,
    focus: FfiBeatFocus,
    peaks_per_second: u32,
) -> Result<FfiAudioAnalysis, FfiError> {
    if path.trim().is_empty() {
        return Err(FfiError::Validation {
            reason: "Audio path must not be empty".to_string(),
        });
    }
    let clamped_pps = peaks_per_second.clamp(1, 200);
    let analysis = analyze_audio(Path::new(&path), focus.into(), clamped_pps)?;
    Ok(analysis.into())
}

struct SessionInner {
    project: Project,
    history: ProjectHistory,
    timeline_revision: u64,
}

/// Stateful editing session holding the active [`Project`] and undo/redo history.
#[derive(uniffi::Object)]
pub struct EditorSession {
    inner: Mutex<SessionInner>,
}

impl EditorSession {
    fn lock_inner(&self) -> std::sync::MutexGuard<'_, SessionInner> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

#[uniffi::export]
impl EditorSession {
    /// Opens an editing session from a serialized `.cutline.json` project string.
    #[uniffi::constructor]
    pub fn from_json(json: String) -> Result<Arc<Self>, FfiError> {
        let project = deserialize_project(&json)?;
        Ok(Arc::new(Self {
            inner: Mutex::new(SessionInner {
                project,
                history: ProjectHistory::new(),
                timeline_revision: 1,
            }),
        }))
    }

    /// Serializes the current project state to JSON for saving on disk.
    pub fn export_json(&self) -> Result<String, FfiError> {
        let guard = self.lock_inner();
        Ok(serialize_project(&guard.project)?)
    }

    /// Returns a read-only snapshot of project metadata, tracks, clips, segments, beats, work area, and revision.
    pub fn get_snapshot(&self) -> FfiTimelineSnapshot {
        let guard = self.lock_inner();
        let project = &guard.project;
        let active_beats = project
            .beats
            .active_beats()
            .into_iter()
            .map(Into::into)
            .collect();

        FfiTimelineSnapshot {
            meta: FfiProjectMeta::from(project),
            export_config: project.export_defaults.into(),
            assets: project.assets.iter().map(Into::into).collect(),
            segments: project.segments.iter().map(Into::into).collect(),
            tracks: project.tracks.iter().map(Into::into).collect(),
            work_area: project.work_area.map(Into::into),
            timeline_revision: guard.timeline_revision,
            active_beats,
            beat_source_asset_id: project.beats.source_asset_id.clone(),
            can_undo: guard.history.can_undo(),
            can_redo: guard.history.can_redo(),
            beat_sensitivity: project.beats.sensitivity,
            beat_min_interval_ms: project.beats.min_interval_ms,
            estimated_bpm: project.beats.estimated_bpm,
            total_duration_ms: total_timeline_duration_ms(project),
        }
    }

    /// Captures a pre-gesture project snapshot so subsequent `record_history = false` edits collapse into one Undo step.
    pub fn begin_gesture(&self) {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        guard.history.begin_gesture(snapshot);
    }

    /// Reverts the project back to the snapshot captured by [`Self::begin_gesture`].
    pub fn cancel_gesture(&self) -> bool {
        let mut guard = self.lock_inner();
        let SessionInner {
            project,
            history,
            timeline_revision,
        } = &mut *guard;
        let reverted = history.cancel_gesture(project);
        if reverted {
            *timeline_revision = timeline_revision.saturating_add(1);
        }
        reverted
    }

    /// Stores decoded beat analysis results in the project state.
    pub fn set_beat_analysis(
        &self,
        source_asset_id: Option<String>,
        estimated_bpm: Option<f32>,
        raw_beats: Vec<FfiBeatMarker>,
    ) {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        guard.history.push_snapshot(snapshot);
        guard.project.beats.source_asset_id = source_asset_id.filter(|id| !id.trim().is_empty());
        guard.project.beats.estimated_bpm = estimated_bpm.filter(|bpm| bpm.is_finite() && *bpm > 0.0);
        guard.project.beats.raw_beats = raw_beats
            .into_iter()
            .map(|b| BeatMarker {
                time_ms: b.time_ms,
                strength: if b.strength.is_finite() {
                    b.strength.clamp(0.0, 1.0)
                } else {
                    0.0
                },
            })
            .collect();
    }

    /// Updates sensitivity (`0.0..=1.0`) and returns newly filtered active beat markers.
    pub fn set_beat_sensitivity(&self, sensitivity: f32) -> Vec<FfiBeatMarker> {
        let mut guard = self.lock_inner();
        let safe_sensitivity = if sensitivity.is_finite() {
            sensitivity.clamp(0.0, 1.0)
        } else {
            guard.project.beats.sensitivity
        };
        guard.project.beats.sensitivity = safe_sensitivity;
        guard
            .project
            .beats
            .active_beats()
            .into_iter()
            .map(Into::into)
            .collect()
    }

    /// Updates minimum beat interval (`80..=500` ms) and returns newly filtered active beat markers.
    pub fn set_beat_min_interval(&self, min_interval_ms: u64) -> Vec<FfiBeatMarker> {
        let mut guard = self.lock_inner();
        guard.project.beats.min_interval_ms = min_interval_ms.clamp(80, 500);
        guard
            .project
            .beats
            .active_beats()
            .into_iter()
            .map(Into::into)
            .collect()
    }

    /// Updates default export settings stored in the project.
    pub fn set_export_config(&self, config: FfiExportConfig) {
        let mut guard = self.lock_inner();
        guard.project.export_defaults = config.into();
    }

    /// Registers a media asset on the project and returns its asset ID.
    #[allow(clippy::too_many_arguments)]
    pub fn add_media_asset(
        &self,
        kind: FfiMediaKind,
        display_name: String,
        source_path: String,
        duration_ms: u64,
        width: Option<u32>,
        height: Option<u32>,
        fps: Option<f32>,
        waveform_peaks: Vec<f32>,
    ) -> Result<String, FfiError> {
        if display_name.trim().is_empty() || source_path.trim().is_empty() {
            return Err(FfiError::Validation {
                reason: "Asset name and source path must not be empty".to_string(),
            });
        }
        let sanitized_fps = fps.filter(|v| v.is_finite() && *v > 0.0);
        let sanitized_peaks: Vec<f32> = waveform_peaks
            .into_iter()
            .map(|p| if p.is_finite() { p.clamp(0.0, 1.0) } else { 0.0 })
            .collect();
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let id = core_add_media_asset(
            &mut guard.project,
            kind.into(),
            display_name,
            source_path,
            duration_ms,
            width,
            height,
            sanitized_fps,
            sanitized_peaks,
        );
        guard.history.push_snapshot(snapshot);
        Ok(id)
    }

    /// Updates cached waveform peaks on an existing asset without pushing an undo step.
    pub fn set_asset_waveform_peaks(
        &self,
        asset_id: String,
        waveform_peaks: Vec<f32>,
    ) -> Result<(), FfiError> {
        if asset_id.trim().is_empty() {
            return Err(FfiError::Validation {
                reason: "Asset ID must not be empty".to_string(),
            });
        }
        let sanitized_peaks: Vec<f32> = waveform_peaks
            .into_iter()
            .map(|p| if p.is_finite() { p.clamp(0.0, 1.0) } else { 0.0 })
            .collect();
        let mut guard = self.lock_inner();
        core_set_waveform(&mut guard.project, &asset_id, sanitized_peaks)?;
        Ok(())
    }

    /// Adds a new Video or Audio track and returns its ID.
    pub fn add_track(&self, kind: FfiTrackKind) -> String {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let id = core_add_track(&mut guard.project, kind.into());
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        id
    }

    /// Toggles mute on a track and returns the new muted state.
    pub fn toggle_track_mute(&self, track_id: String) -> Result<bool, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let muted = core_toggle_track_mute(&mut guard.project, &track_id)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(muted)
    }

    /// Deletes an additional track (requires keeping at least one Video and one Audio track).
    pub fn delete_track(&self, track_id: String) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        core_delete_track(&mut guard.project, &track_id)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Adds a clip to the specified track and returns the created clip ID.
    pub fn add_clip(
        &self,
        track_id: String,
        asset_id: String,
        requested_start_ms: Option<u64>,
        source_in_ms: u64,
        source_out_ms: u64,
        speed: f32,
    ) -> Result<String, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let clip_id = add_clip_to_track(
            &mut guard.project,
            &track_id,
            &asset_id,
            requested_start_ms,
            source_in_ms,
            source_out_ms,
            speed,
        )?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(clip_id)
    }

    /// Moves a clip in time or between compatible tracks with optional history recording.
    pub fn move_clip(
        &self,
        clip_id: String,
        target_track_id: String,
        requested_start_ms: u64,
        snap_threshold_ms: u64,
        playhead_ms: Option<u64>,
        record_history: bool,
    ) -> Result<FfiEditFeedback, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = if record_history {
            Some(guard.project.clone())
        } else {
            None
        };
        let feedback = core_move_clip(
            &mut guard.project,
            &clip_id,
            &target_track_id,
            requested_start_ms,
            snap_threshold_ms,
            playhead_ms,
        )?;
        if let Some(before) = snapshot {
            guard.history.push_snapshot(before);
        } else {
            guard.history.ensure_gesture_committed();
        }
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(feedback.into())
    }

    /// Trims a clip boundary with snapping, collision clamping, and optional history recording.
    pub fn trim_clip(
        &self,
        clip_id: String,
        edge: FfiTrimEdge,
        requested_ms: u64,
        snap_threshold_ms: u64,
        playhead_ms: Option<u64>,
        record_history: bool,
    ) -> Result<FfiEditFeedback, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = if record_history {
            Some(guard.project.clone())
        } else {
            None
        };
        let feedback = core_trim_clip(
            &mut guard.project,
            &clip_id,
            edge.into(),
            requested_ms,
            snap_threshold_ms,
            playhead_ms,
        )?;
        if let Some(before) = snapshot {
            guard.history.push_snapshot(before);
        } else {
            guard.history.ensure_gesture_committed();
        }
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(feedback.into())
    }

    /// Splits a clip at `split_at_ms` and returns `[left_clip_id, right_clip_id]`.
    pub fn split_clip(&self, clip_id: String, split_at_ms: u64) -> Result<Vec<String>, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let (left_id, right_id) = core_split_clip(&mut guard.project, &clip_id, split_at_ms)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(vec![left_id, right_id])
    }

    /// Duplicates a clip immediately after the original without collisions.
    pub fn duplicate_clip(&self, clip_id: String) -> Result<String, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let new_id = core_duplicate_clip(&mut guard.project, &clip_id)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(new_id)
    }

    /// Updates clip playback speed (`0.25..=4.0`) without overlapping subsequent clips.
    pub fn set_clip_speed(&self, clip_id: String, speed: f32) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        core_set_clip_speed(&mut guard.project, &clip_id, speed)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Sets or clears a piecewise velocity speed curve (`0.15..=8.0`) on a clip.
    pub fn set_clip_speed_ramp(
        &self,
        clip_id: String,
        points: Option<Vec<FfiSpeedPoint>>,
        record_history: bool,
    ) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = if record_history {
            Some(guard.project.clone())
        } else {
            None
        };
        let converted = points.map(|pts| pts.into_iter().map(Into::into).collect());
        core_set_clip_speed_ramp(&mut guard.project, &clip_id, converted)?;
        if let Some(snap) = snapshot {
            guard.history.push_snapshot(snap);
        }
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Applies a built-in velocity preset to a clip.
    pub fn apply_speed_preset(
        &self,
        clip_id: String,
        preset: FfiSpeedPreset,
    ) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        core_apply_speed_preset(&mut guard.project, &clip_id, preset.into())?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Enables or disables reverse playback on a clip.
    pub fn set_clip_reversed(&self, clip_id: String, reversed: bool) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        core_set_clip_reversed(&mut guard.project, &clip_id, reversed)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Inserts a still-image freeze frame clip at `timeline_at_ms` and returns its new clip ID.
    pub fn insert_freeze_frame(
        &self,
        clip_id: String,
        timeline_at_ms: u64,
        still_image_path: String,
        duration_ms: u64,
    ) -> Result<String, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let new_id = core_insert_freeze_frame(
            &mut guard.project,
            &clip_id,
            timeline_at_ms,
            still_image_path,
            duration_ms,
        )?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(new_id)
    }

    /// Maps local timeline offset inside a clip into absolute source timestamp (ms).
    pub fn map_clip_timeline_to_source_ms(
        &self,
        clip_id: String,
        local_timeline_ms: u64,
    ) -> Result<u64, FfiError> {
        let guard = self.lock_inner();
        Ok(core_map_clip_timeline_to_source_ms(
            &guard.project,
            &clip_id,
            local_timeline_ms,
        )?)
    }

    /// Deletes a clip from the timeline.
    pub fn delete_clip(&self, clip_id: String) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        core_delete_clip(&mut guard.project, &clip_id)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Sets the work area `[start_ms..end_ms]` for loop/pre-render.
    pub fn set_work_area(&self, start_ms: u64, end_ms: u64) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        core_set_work_area(&mut guard.project, start_ms, end_ms)?;
        Ok(())
    }

    /// Clears the active work area selection.
    pub fn clear_work_area(&self) {
        let mut guard = self.lock_inner();
        core_clear_work_area(&mut guard.project);
    }

    /// Creates a named slice (`ClipSegment`) from an imported asset.
    pub fn add_segment(
        &self,
        asset_id: String,
        name: String,
        source_in_ms: u64,
        source_out_ms: u64,
    ) -> Result<String, FfiError> {
        let mut guard = self.lock_inner();
        let id = core_add_segment(&mut guard.project, &asset_id, &name, source_in_ms, source_out_ms)?;
        Ok(id)
    }

    /// Deletes a saved slice (`ClipSegment`) by ID.
    pub fn delete_segment(&self, segment_id: String) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        core_delete_segment(&mut guard.project, &segment_id)?;
        Ok(())
    }

    /// Places a saved segment onto `track_id` near `start_ms` and records Undo history.
    pub fn add_segment_to_timeline(
        &self,
        segment_id: String,
        track_id: String,
        start_ms: u64,
    ) -> Result<String, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let clip_id =
            core_add_segment_to_timeline(&mut guard.project, &segment_id, &track_id, start_ms)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(clip_id)
    }

    /// Stores or clears the generated proxy file path on a media asset.
    pub fn set_asset_proxy_path(
        &self,
        asset_id: String,
        proxy_path: Option<String>,
    ) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        core_set_asset_proxy_path(&mut guard.project, &asset_id, proxy_path)?;
        Ok(())
    }

    /// Updates project proxy configuration settings.
    pub fn update_proxy_config(&self, proxy: FfiProxyConfig) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        core_update_proxy_config(&mut guard.project, proxy.into())?;
        Ok(())
    }

    /// Attaches an effect instance to a clip and returns its instance ID.
    pub fn add_clip_effect(
        &self,
        clip_id: String,
        effect_id: String,
        default_params: HashMap<String, f32>,
    ) -> Result<String, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let params: BTreeMap<String, f32> = default_params.into_iter().collect();
        let instance_id = core_add_clip_effect(&mut guard.project, &clip_id, &effect_id, params)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(instance_id)
    }

    /// Removes an effect instance from a clip.
    pub fn remove_clip_effect(
        &self,
        clip_id: String,
        instance_id: String,
    ) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        core_remove_clip_effect(&mut guard.project, &clip_id, &instance_id)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Toggles an effect instance on a clip and returns its new `enabled` state.
    pub fn toggle_clip_effect(
        &self,
        clip_id: String,
        instance_id: String,
    ) -> Result<bool, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let enabled = core_toggle_clip_effect(&mut guard.project, &clip_id, &instance_id)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(enabled)
    }

    /// Updates a parameter on an effect instance with optional Undo history recording.
    pub fn set_clip_effect_param(
        &self,
        clip_id: String,
        instance_id: String,
        key: String,
        value: f32,
        record_history: bool,
    ) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = if record_history {
            Some(guard.project.clone())
        } else {
            None
        };
        core_set_clip_effect_param(&mut guard.project, &clip_id, &instance_id, &key, value)?;
        if let Some(before) = snapshot {
            guard.history.push_snapshot(before);
        } else {
            guard.history.ensure_gesture_committed();
        }
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Assigns or updates an incoming transition on `clip_id` (duration clamped to `[50ms .. clip/2]`).
    pub fn set_clip_transition_in(
        &self,
        clip_id: String,
        transition_id: String,
        duration_ms: u64,
        params: HashMap<String, f32>,
    ) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let btree: BTreeMap<String, f32> = params.into_iter().collect();
        core_set_clip_transition_in(
            &mut guard.project,
            &clip_id,
            &transition_id,
            duration_ms,
            btree,
        )?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Clears the incoming transition from `clip_id`.
    pub fn clear_clip_transition_in(&self, clip_id: String) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        core_clear_clip_transition_in(&mut guard.project, &clip_id)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Updates spatial transform and opacity on `clip_id`, supporting gesture coalescing via `record_history`.
    pub fn set_clip_transform(
        &self,
        clip_id: String,
        transform: FfiClipTransform,
        record_history: bool,
    ) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = if record_history {
            Some(guard.project.clone())
        } else {
            None
        };
        core_set_clip_transform(&mut guard.project, &clip_id, transform.into())?;
        if let Some(before) = snapshot {
            guard.history.push_snapshot(before);
        } else {
            guard.history.ensure_gesture_committed();
        }
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Resets spatial transform and opacity on `clip_id` back to identity defaults.
    pub fn reset_clip_transform(&self, clip_id: String) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        core_reset_clip_transform(&mut guard.project, &clip_id)?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Inserts or updates a keyframe on `clip_id` for `property` at `local_ms` (+/- 20ms merge).
    pub fn upsert_keyframe(
        &self,
        clip_id: String,
        property: String,
        local_ms: u64,
        value: f32,
        easing: FfiEasingCurve,
        record_history: bool,
    ) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = if record_history {
            Some(guard.project.clone())
        } else {
            None
        };
        core_upsert_keyframe(
            &mut guard.project,
            &clip_id,
            &property,
            local_ms,
            value,
            easing.into(),
        )?;
        if let Some(before) = snapshot {
            guard.history.push_snapshot(before);
        } else {
            guard.history.ensure_gesture_committed();
        }
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Deletes a keyframe near `local_ms` on `clip_id` for `property`.
    pub fn delete_keyframe(
        &self,
        clip_id: String,
        property: String,
        local_ms: u64,
    ) -> Result<bool, FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        let removed = core_delete_keyframe(&mut guard.project, &clip_id, &property, local_ms)?;
        if removed {
            guard.history.push_snapshot(snapshot);
            guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        }
        Ok(removed)
    }

    /// Updates the outgoing interpolation easing curve for a keyframe index on `property`.
    pub fn set_keyframe_easing(
        &self,
        clip_id: String,
        property: String,
        keyframe_index: u32,
        easing: FfiEasingCurve,
    ) -> Result<(), FfiError> {
        let mut guard = self.lock_inner();
        let snapshot = guard.project.clone();
        core_set_keyframe_easing(
            &mut guard.project,
            &clip_id,
            &property,
            keyframe_index as usize,
            easing.into(),
        )?;
        guard.history.push_snapshot(snapshot);
        guard.timeline_revision = guard.timeline_revision.saturating_add(1);
        Ok(())
    }

    /// Evaluates animated transform and effect parameter state on `clip_id` at `local_ms`.
    pub fn evaluate_clip_at(
        &self,
        clip_id: String,
        local_ms: u64,
    ) -> Result<FfiEvaluatedClipState, FfiError> {
        let guard = self.lock_inner();
        Ok(core_evaluate_clip_at(&guard.project, &clip_id, local_ms)?.into())
    }

    /// Undoes the last timeline mutation.
    pub fn undo(&self) -> bool {
        let mut guard = self.lock_inner();
        let SessionInner {
            project,
            history,
            timeline_revision,
        } = &mut *guard;
        let changed = history.undo(project);
        if changed {
            *timeline_revision = timeline_revision.saturating_add(1);
        }
        changed
    }

    /// Re-applies the last undone timeline mutation.
    pub fn redo(&self) -> bool {
        let mut guard = self.lock_inner();
        let SessionInner {
            project,
            history,
            timeline_revision,
        } = &mut *guard;
        let changed = history.redo(project);
        if changed {
            *timeline_revision = timeline_revision.saturating_add(1);
        }
        changed
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ffi_session_timeline_gestures_and_beats_roundtrip() {
        let presets = list_project_presets();
        assert_eq!(presets.len(), 4);

        let json = create_project_json(
            "FFI Session Test".to_string(),
            presets[0].width,
            presets[0].height,
            60,
            FfiProxyConfig {
                enabled: true,
                resolution_preset: FfiProxyResolution::P540,
                fps_limit: None,
                keyframe_interval_ms: 500,
                quality: FfiProxyQuality::Medium,
            },
        )
        .expect("ffi create should succeed");

        let session = EditorSession::from_json(json).expect("session open should succeed");
        let snap = session.get_snapshot();
        assert_eq!(snap.tracks.len(), 2);

        session.set_beat_analysis(
            None,
            Some(120.0),
            vec![
                FfiBeatMarker {
                    time_ms: 1000,
                    strength: 0.9,
                },
                FfiBeatMarker {
                    time_ms: 1500,
                    strength: 0.25,
                },
            ],
        );

        let high = session.set_beat_sensitivity(0.95);
        assert_eq!(high.len(), 2);
        let low = session.set_beat_sensitivity(0.10);
        assert_eq!(low.len(), 1);

        let video_track_id = snap.tracks[0].id.clone();
        let v2_id = session.add_track(FfiTrackKind::Video);
        assert!(session.toggle_track_mute(v2_id.clone()).unwrap());
        session.delete_track(v2_id.clone()).unwrap();
        assert_eq!(session.get_snapshot().tracks.len(), 2);
        assert!(session.undo());
        assert_eq!(session.get_snapshot().tracks.len(), 3);
        session.delete_track(v2_id).unwrap();

        let asset_id = session
            .add_media_asset(
                FfiMediaKind::Video,
                "intro.mp4".to_string(),
                "/tmp/intro.mp4".to_string(),
                8000,
                Some(1080),
                Some(1920),
                Some(60.0),
                Vec::new(),
            )
            .unwrap();
        let clip_id = session
            .add_clip(video_track_id.clone(), asset_id, Some(0), 0, 4000, 1.0)
            .unwrap();

        // Gesture transaction: multiple move_clip(record_history = false) collapse into 1 undo.
        session.begin_gesture();
        for pos in [200, 500, 900] {
            session
                .move_clip(clip_id.clone(), video_track_id.clone(), pos, 0, None, false)
                .unwrap();
        }
        assert_eq!(
            session.get_snapshot().tracks[0].clips[0].timeline_start_ms,
            900
        );
        assert!(session.undo());
        assert_eq!(
            session.get_snapshot().tracks[0].clips[0].timeline_start_ms,
            0
        );

        let dup_id = session.duplicate_clip(clip_id.clone()).unwrap();
        assert_eq!(session.get_snapshot().tracks[0].clips.len(), 2);
        session.set_clip_speed(dup_id, 2.0).unwrap();
        assert_eq!(
            session.get_snapshot().tracks[0].clips[1].timeline_duration_ms,
            2000
        );

        let halves = session.split_clip(clip_id, 2000).unwrap();
        assert_eq!(halves.len(), 2);
        assert!(session.get_snapshot().can_undo);

        let rev_before = session.get_snapshot().timeline_revision;
        session.set_work_area(500, 2500).unwrap();
        assert_eq!(
            session.get_snapshot().work_area,
            Some(FfiWorkArea {
                start_ms: 500,
                end_ms: 2500
            })
        );

        let asset_id_for_seg = session.get_snapshot().assets[0].id.clone();
        let seg_id = session
            .add_segment(asset_id_for_seg.clone(), "Cut 1".to_string(), 1000, 3000)
            .unwrap();
        let placed_clip_id = session
            .add_segment_to_timeline(seg_id.clone(), video_track_id.clone(), 0)
            .unwrap();
        assert!(!placed_clip_id.is_empty());
        assert!(session.get_snapshot().timeline_revision > rev_before);

        session
            .set_asset_proxy_path(asset_id_for_seg, Some("/tmp/intro_proxy.mp4".to_string()))
            .unwrap();
        assert_eq!(
            session.get_snapshot().assets[0].proxy_path.as_deref(),
            Some("/tmp/intro_proxy.mp4")
        );
        session.delete_segment(seg_id).unwrap();
        session.clear_work_area();
        assert!(session.get_snapshot().work_area.is_none());

        let exported = session.export_json().unwrap();
        let meta = parse_project_meta(exported).unwrap();
        assert_eq!(meta.name, "FFI Session Test");

        let h264 = calc_recommended_bitrate(meta.width, meta.height, meta.fps, FfiVideoCodec::H264);
        let h265 = calc_recommended_bitrate(meta.width, meta.height, meta.fps, FfiVideoCodec::H265);
        assert!(h264 > h265);

        // Effects & transitions FFI roundtrip
        let first_clip_id = session.get_snapshot().tracks[0].clips[0].id.clone();
        let mut defaults = HashMap::new();
        defaults.insert("exposure".to_string(), 0.0);
        let fx_id = session
            .add_clip_effect(first_clip_id.clone(), "color-basic".to_string(), defaults)
            .unwrap();
        assert!(!session
            .toggle_clip_effect(first_clip_id.clone(), fx_id.clone())
            .unwrap());
        session
            .set_clip_effect_param(
                first_clip_id.clone(),
                fx_id.clone(),
                "exposure".to_string(),
                0.75,
                true,
            )
            .unwrap();
        session
            .set_clip_transition_in(
                first_clip_id.clone(),
                "flash-white".to_string(),
                300,
                HashMap::new(),
            )
            .unwrap();
        let snap_fx = session.get_snapshot();
        assert_eq!(snap_fx.tracks[0].clips[0].effects.len(), 1);
        assert_eq!(
            snap_fx.tracks[0].clips[0]
                .transition_in
                .as_ref()
                .unwrap()
                .transition_id,
            "flash-white"
        );
        session.clear_clip_transition_in(first_clip_id.clone()).unwrap();
        session.remove_clip_effect(first_clip_id.clone(), fx_id).unwrap();

        // Transform gesture & reset roundtrip
        session.begin_gesture();
        session
            .set_clip_transform(
                first_clip_id.clone(),
                FfiClipTransform {
                    offset_x: 0.25,
                    offset_y: -0.15,
                    scale: 1.5,
                    rotation_deg: 22.5,
                    opacity: 0.8,
                },
                false,
            )
            .unwrap();
        let xform = session.get_snapshot().tracks[0].clips[0].transform;
        assert!((xform.scale - 1.5).abs() < 0.001);
        session.reset_clip_transform(first_clip_id.clone()).unwrap();
        assert!((session.get_snapshot().tracks[0].clips[0].transform.scale - 1.0).abs() < 0.001);
        assert!(session.undo());
        assert!((session.get_snapshot().tracks[0].clips[0].transform.scale - 1.5).abs() < 0.001);
        assert!(session.undo());
        assert!((session.get_snapshot().tracks[0].clips[0].transform.scale - 1.0).abs() < 0.001);

        // Keyframe & easing FFI roundtrip
        session
            .upsert_keyframe(
                first_clip_id.clone(),
                "transform.opacity".to_string(),
                0,
                0.2,
                FfiEasingCurve::Linear,
                true,
            )
            .unwrap();
        session
            .upsert_keyframe(
                first_clip_id.clone(),
                "transform.opacity".to_string(),
                1000,
                1.0,
                FfiEasingCurve::EaseOut,
                true,
            )
            .unwrap();
        let eval_mid = session.evaluate_clip_at(first_clip_id.clone(), 500).unwrap();
        assert!((eval_mid.transform.opacity - 0.6).abs() < 0.01);
        session
            .set_keyframe_easing(
                first_clip_id.clone(),
                "transform.opacity".to_string(),
                0,
                FfiEasingCurve::CubicBezier {
                    x1: 0.1,
                    y1: 0.9,
                    x2: 0.2,
                    y2: 1.0,
                },
            )
            .unwrap();
        let eval_steep = session.evaluate_clip_at(first_clip_id.clone(), 250).unwrap();
        assert!(eval_steep.transform.opacity > 0.65);
        assert!(session
            .delete_keyframe(first_clip_id, "transform.opacity".to_string(), 1000)
            .unwrap());

        let catalog_json = include_str!("../../../effects-catalog/index.json");
        let parsed_index = parse_catalog_index_json(catalog_json.to_string()).unwrap();
        assert_eq!(parsed_index.packages.len(), 23);
        let manifest_toml =
            include_str!("../../../effects-catalog/effects/color-basic/manifest.toml");
        let parsed_manifest = parse_effect_manifest_toml(manifest_toml.to_string()).unwrap();
        assert_eq!(parsed_manifest.id, "color-basic");
    }
}
