use cutline_core::{
    core_version as core_crate_version, create_project, deserialize_project,
    recommended_bitrate_kbps, serialize_project, CoreError, ProxyConfig, ProxyQuality,
    ProxyResolution, Resolution, ResolutionPresetSpec, VideoCodec,
};

uniffi::setup_scaffolding!();

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiError {
    #[error("{reason}")]
    Validation { reason: String },
    #[error("{reason}")]
    Serialization { reason: String },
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
    Ok(FfiProjectMeta {
        id: project.meta.id,
        name: project.meta.name,
        width: project.meta.resolution.width,
        height: project.meta.resolution.height,
        fps: project.meta.fps,
        proxy: project.meta.proxy.into(),
        created_at_ms: project.meta.created_at_ms,
        updated_at_ms: project.meta.updated_at_ms,
    })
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ffi_create_parse_and_bitrate_roundtrip() {
        let presets = list_project_presets();
        assert_eq!(presets.len(), 4);

        let json = create_project_json(
            "FFI Test".to_string(),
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

        let meta = parse_project_meta(json).expect("ffi parse should succeed");
        assert_eq!(meta.name, "FFI Test");
        assert_eq!(meta.width, 1080);
        assert_eq!(meta.height, 1920);
        assert_eq!(meta.fps, 60);

        let h264 = calc_recommended_bitrate(meta.width, meta.height, meta.fps, FfiVideoCodec::H264);
        let h265 = calc_recommended_bitrate(meta.width, meta.height, meta.fps, FfiVideoCodec::H265);
        assert!(h264 > h265);
    }
}
