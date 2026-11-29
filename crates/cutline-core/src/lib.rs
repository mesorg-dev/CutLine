pub mod error;
pub mod models;
pub mod project;

pub use error::CoreError;
pub use models::{
    BitrateMode, ExportConfig, ExportFormat, Project, ProjectMeta, ProxyConfig, ProxyQuality,
    ProxyResolution, Resolution, ResolutionPreset, ResolutionPresetSpec, VideoCodec,
    DEFAULT_AUDIO_BITRATE_KBPS, DEFAULT_PROXY_KEYFRAME_INTERVAL_MS, MAX_DIMENSION, MAX_FPS,
    MIN_DIMENSION, MIN_FPS,
};
pub use project::{
    core_version, create_project, deserialize_project, recommended_bitrate_kbps,
    serialize_project, validate_project_params,
};

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn create_project_succeeds_for_presets() {
        let presets = [
            (ResolutionPreset::Vertical1080, 1080, 1920),
            (ResolutionPreset::Square1080, 1080, 1080),
            (ResolutionPreset::Landscape1080, 1920, 1080),
            (ResolutionPreset::Vertical720, 720, 1280),
            (ResolutionPreset::Custom(1440, 2560), 1440, 2560),
        ];

        for (preset, expected_w, expected_h) in presets {
            let project = create_project(
                "  My Edit  ",
                Resolution::from_preset(preset),
                60,
                ProxyConfig::default(),
            )
            .expect("preset project should be valid");

            assert_eq!(project.meta.name, "My Edit");
            assert_eq!(project.meta.resolution.width, expected_w);
            assert_eq!(project.meta.resolution.height, expected_h);
            assert_eq!(project.meta.fps, 60);
            assert_eq!(project.meta.id.len(), 36);
            assert_eq!(project.export_defaults, ExportConfig::default());
        }
    }

    #[test]
    fn create_project_rejects_empty_name() {
        let err = create_project(
            "   ",
            Resolution::from_preset(ResolutionPreset::Vertical1080),
            30,
            ProxyConfig::default(),
        )
        .unwrap_err();
        assert_eq!(err, CoreError::EmptyProjectName);
    }

    #[test]
    fn create_project_rejects_odd_and_out_of_range_dimensions() {
        let odd_width = create_project(
            "Odd W",
            Resolution::new(1081, 1920),
            30,
            ProxyConfig::default(),
        )
        .unwrap_err();
        assert_eq!(
            odd_width,
            CoreError::OddResolutionDimension {
                dimension: "width",
                value: 1081,
            }
        );

        let odd_height = create_project(
            "Odd H",
            Resolution::new(1080, 1921),
            30,
            ProxyConfig::default(),
        )
        .unwrap_err();
        assert_eq!(
            odd_height,
            CoreError::OddResolutionDimension {
                dimension: "height",
                value: 1921,
            }
        );

        let too_small = create_project(
            "Small",
            Resolution::new(254, 1080),
            30,
            ProxyConfig::default(),
        )
        .unwrap_err();
        assert_eq!(
            too_small,
            CoreError::ResolutionOutOfRange {
                dimension: "width",
                value: 254,
                min: MIN_DIMENSION,
                max: MAX_DIMENSION,
            }
        );

        let too_large = create_project(
            "Large",
            Resolution::new(1920, 4098),
            30,
            ProxyConfig::default(),
        )
        .unwrap_err();
        assert_eq!(
            too_large,
            CoreError::ResolutionOutOfRange {
                dimension: "height",
                value: 4098,
                min: MIN_DIMENSION,
                max: MAX_DIMENSION,
            }
        );
    }

    #[test]
    fn create_project_validates_fps_and_proxy_limits() {
        let low_fps = create_project(
            "Low FPS",
            Resolution::from_preset(ResolutionPreset::Landscape1080),
            14,
            ProxyConfig::default(),
        )
        .unwrap_err();
        assert_eq!(
            low_fps,
            CoreError::InvalidFps {
                value: 14,
                min: MIN_FPS,
                max: MAX_FPS,
            }
        );

        let high_fps = create_project(
            "High FPS",
            Resolution::from_preset(ResolutionPreset::Landscape1080),
            121,
            ProxyConfig::default(),
        )
        .unwrap_err();
        assert_eq!(
            high_fps,
            CoreError::InvalidFps {
                value: 121,
                min: MIN_FPS,
                max: MAX_FPS,
            }
        );

        let bad_proxy_fps = create_project(
            "Bad Proxy FPS",
            Resolution::from_preset(ResolutionPreset::Landscape1080),
            30,
            ProxyConfig {
                fps_limit: Some(10),
                ..ProxyConfig::default()
            },
        )
        .unwrap_err();
        assert_eq!(
            bad_proxy_fps,
            CoreError::InvalidProxyFpsLimit {
                value: 10,
                min: MIN_FPS,
                max: MAX_FPS,
            }
        );

        let zero_keyframe = create_project(
            "Zero KF",
            Resolution::from_preset(ResolutionPreset::Landscape1080),
            30,
            ProxyConfig {
                keyframe_interval_ms: 0,
                ..ProxyConfig::default()
            },
        )
        .unwrap_err();
        assert_eq!(zero_keyframe, CoreError::InvalidKeyframeInterval { value: 0 });
    }

    #[test]
    fn serialize_and_deserialize_roundtrip() {
        let project = create_project(
            "Travel Vlog",
            Resolution::from_preset(ResolutionPreset::Vertical1080),
            60,
            ProxyConfig {
                enabled: true,
                resolution_preset: ProxyResolution::P720,
                fps_limit: Some(30),
                keyframe_interval_ms: 500,
                quality: ProxyQuality::High,
            },
        )
        .expect("project creation should succeed");

        let json = serialize_project(&project).expect("serialize should succeed");
        let parsed = deserialize_project(&json).expect("deserialize should succeed");
        assert_eq!(project, parsed);
    }

    #[test]
    fn deserialize_rejects_malformed_or_invalid_project_json() {
        assert!(matches!(
            deserialize_project("{invalid"),
            Err(CoreError::Serialization(_))
        ));

        let mut project = create_project(
            "Valid",
            Resolution::from_preset(ResolutionPreset::Square1080),
            30,
            ProxyConfig::default(),
        )
        .unwrap();
        project.meta.fps = 200;
        let bad_json = serialize_project(&project).unwrap();
        assert_eq!(
            deserialize_project(&bad_json).unwrap_err(),
            CoreError::InvalidFps {
                value: 200,
                min: MIN_FPS,
                max: MAX_FPS,
            }
        );
    }

    #[test]
    fn recommended_bitrate_scales_with_resolution_fps_and_codec() {
        let r720 = Resolution::from_preset(ResolutionPreset::Vertical720);
        let r1080 = Resolution::from_preset(ResolutionPreset::Vertical1080);

        let b_720_30_h264 = recommended_bitrate_kbps(r720, 30, VideoCodec::H264);
        let b_1080_30_h264 = recommended_bitrate_kbps(r1080, 30, VideoCodec::H264);
        let b_1080_60_h264 = recommended_bitrate_kbps(r1080, 60, VideoCodec::H264);
        let b_1080_30_h265 = recommended_bitrate_kbps(r1080, 30, VideoCodec::H265);

        assert_eq!(b_1080_30_h264, 10_000);
        assert!(b_720_30_h264 < b_1080_30_h264);
        assert!(b_1080_30_h264 < b_1080_60_h264);
        assert!(b_1080_30_h265 < b_1080_30_h264);
        assert_eq!(b_1080_30_h265, 7_000);

        // Minimum floor check
        let tiny = Resolution::new(256, 256);
        assert!(recommended_bitrate_kbps(tiny, 15, VideoCodec::H265) >= 1_000);
    }
}
