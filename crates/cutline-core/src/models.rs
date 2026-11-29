use serde::{Deserialize, Serialize};

pub const MIN_DIMENSION: u32 = 256;
pub const MAX_DIMENSION: u32 = 4096;
pub const MIN_FPS: u32 = 15;
pub const MAX_FPS: u32 = 120;
pub const DEFAULT_PROXY_KEYFRAME_INTERVAL_MS: u32 = 500;
pub const DEFAULT_AUDIO_BITRATE_KBPS: u32 = 192;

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

/// Root Cutline project document.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Project {
    pub meta: ProjectMeta,
    pub export_defaults: ExportConfig,
}
