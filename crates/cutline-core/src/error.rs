use thiserror::Error;

/// Errors returned by `cutline-core` validation and serialization operations.
#[derive(Debug, Error, Clone, PartialEq, Eq)]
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

    #[error("Serialization error: {0}")]
    Serialization(String),
}
