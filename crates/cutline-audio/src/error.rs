use thiserror::Error;

/// Errors produced during audio decoding and analysis.
#[derive(Debug, Error)]
pub enum AudioError {
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),

    #[error("Unsupported audio format or container: {0}")]
    UnsupportedFormat(String),

    #[error("No playable audio track found in file")]
    NoAudioTrack,

    #[error("Audio decoding failed: {0}")]
    Decode(String),

    #[error("Decoded audio contains no samples")]
    EmptyAudio,
}
