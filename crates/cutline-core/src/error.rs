use crate::models::TrackKind;
use thiserror::Error;

/// Errors returned by `cutline-core` validation, timeline, and serialization operations.
#[derive(Debug, Error, Clone, PartialEq)]
pub enum CoreError {
    #[error("Project name must not be empty")]
    EmptyProjectName,

    #[error("Resolution dimension {dimension} ({value}px) must be between {min} and {max}")]
    ResolutionOutOfRange {
        dimension: &'static str,
        value: u32,
        min: u32,
        max: u32,
    },

    #[error("Resolution dimension {dimension} ({value}px) must be an even number")]
    OddResolutionDimension {
        dimension: &'static str,
        value: u32,
    },

    #[error("FPS ({value}) must be between {min} and {max}")]
    InvalidFps { value: u32, min: u32, max: u32 },

    #[error("Proxy FPS limit ({value}) must be between {min} and {max}")]
    InvalidProxyFpsLimit { value: u32, min: u32, max: u32 },

    #[error("Proxy keyframe interval ({value}ms) must be greater than 0")]
    InvalidKeyframeInterval { value: u32 },

    #[error("Media asset not found: {0}")]
    AssetNotFound(String),

    #[error("Track not found: {0}")]
    TrackNotFound(String),

    #[error("Clip not found: {0}")]
    ClipNotFound(String),

    #[error("Track is locked: {0}")]
    TrackLocked(String),

    #[error("Cannot delete the last remaining {kind:?} track")]
    CannotDeleteLastTrack { kind: TrackKind },

    #[error("Asset media kind does not match target track ({track_id})")]
    IncompatibleTrackKind { track_id: String },

    #[error("Invalid source range [{source_in_ms}..{source_out_ms}] for asset duration {asset_duration_ms}ms")]
    InvalidSourceRange {
        source_in_ms: u64,
        source_out_ms: u64,
        asset_duration_ms: u64,
    },

    #[error("Clip speed ({0}) must be within 0.25..=4.0")]
    InvalidClipSpeed(f32),

    #[error("Invalid speed ramp: {0}")]
    InvalidSpeedRamp(String),

    #[error("Invalid freeze frame: {0}")]
    InvalidFreezeFrame(String),

    #[error("Split timestamp {split_at_ms}ms must fall strictly inside the clip")]
    InvalidSplitPoint { split_at_ms: u64 },

    #[error("Work area end ({end_ms}ms) must be greater than start ({start_ms}ms)")]
    InvalidWorkArea { start_ms: u64, end_ms: u64 },

    #[error("Clip segment not found: {0}")]
    SegmentNotFound(String),

    #[error("Segment name must not be empty")]
    InvalidSegmentName,

    #[error("Effect instance not found: {0}")]
    EffectInstanceNotFound(String),

    #[error("Invalid effect parameter '{key}': {reason}")]
    InvalidEffectParam { key: String, reason: String },

    #[error("Invalid effect manifest: {0}")]
    InvalidEffectManifest(String),

    #[error("Invalid effects catalog index: {0}")]
    InvalidCatalogIndex(String),

    #[error("Serialization error: {0}")]
    Serialization(String),
}
