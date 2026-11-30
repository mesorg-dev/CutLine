pub mod effects;
pub mod error;
pub mod keyframes;
pub mod models;
pub mod project;
pub mod speed;
pub mod timeline;

pub use effects::{
    parse_catalog_index, parse_effect_manifest, CatalogEntry, CatalogIndex, EffectKind,
    EffectManifest, EffectParamSpec,
};
pub use error::CoreError;
pub use keyframes::{
    effect_param_key, evaluate_clip_state, evaluate_curve, evaluate_track, solve_cubic_bezier,
    EasingCurve, EvaluatedClipState, Keyframe, KeyframeTrack, KEYFRAME_MERGE_TOLERANCE_MS,
    KF_OFFSET_X, KF_OFFSET_Y, KF_OPACITY, KF_ROTATION, KF_SCALE,
};
pub use models::{
    BeatTrackState, BitrateMode, ClipSegment, ClipTransform, EffectInstance, ExportConfig,
    ExportFormat, MediaAsset, MediaKind, Project, ProjectMeta, ProxyConfig, ProxyQuality,
    ProxyResolution, Resolution, ResolutionPreset, ResolutionPresetSpec, TimelineClip, Track,
    TrackKind, TransitionRef, VideoCodec, WorkArea, DEFAULT_AUDIO_BITRATE_KBPS,
    DEFAULT_BEAT_MIN_INTERVAL_MS, DEFAULT_BEAT_SENSITIVITY, DEFAULT_PROXY_KEYFRAME_INTERVAL_MS,
    MAX_CLIP_SPEED, MAX_DIMENSION, MAX_EDIT_CLIP_SPEED, MAX_FPS, MAX_TRANSFORM_OFFSET,
    MAX_TRANSFORM_OPACITY, MAX_TRANSFORM_ROTATION_DEG, MAX_TRANSFORM_SCALE, MIN_CLIP_SPEED,
    MIN_DIMENSION, MIN_EDIT_CLIP_SPEED, MIN_FPS, MIN_TRANSFORM_OFFSET, MIN_TRANSFORM_OPACITY,
    MIN_TRANSFORM_ROTATION_DEG, MIN_TRANSFORM_SCALE,
};
pub use project::{
    core_version, create_project, deserialize_project, recommended_bitrate_kbps,
    serialize_project, validate_project_params, validate_proxy_config,
};
pub use speed::{
    compute_ramp_duration_ms, evaluate_speed_at_progress, map_forward_source_to_timeline_ms,
    map_timeline_to_source_offset_ms, normalize_speed_points, split_speed_ramp_at, SpeedPoint,
    SpeedPreset, DEFAULT_FREEZE_DURATION_MS, MAX_FREEZE_DURATION_MS, MAX_SPEED_RAMP,
    MIN_FREEZE_DURATION_MS, MIN_SPEED_RAMP,
};
pub use timeline::{
    add_clip_effect, add_clip_to_track, add_media_asset, add_segment, add_segment_to_timeline,
    add_track, apply_speed_preset, clamp_transition_duration_ms, clear_clip_transition_in,
    clear_work_area, delete_clip, delete_keyframe, delete_segment, delete_track, duplicate_clip,
    evaluate_clip_at, frame_duration_ms, insert_freeze_frame, map_clip_timeline_to_source_ms,
    move_clip, quantize_to_frame, remove_clip_effect, reset_clip_transform, set_asset_proxy_path,
    set_asset_waveform_peaks, set_clip_effect_param, set_clip_reversed, set_clip_speed,
    set_clip_speed_ramp, set_clip_transform, set_clip_transition_in, set_keyframe_easing,
    set_work_area, snap_time, split_clip, toggle_clip_effect, toggle_track_mute,
    total_timeline_duration_ms, trim_clip, update_proxy_config, upsert_keyframe, EditFeedback,
    ProjectHistory, SnapResult, SnapTarget, TrimEdge, MAX_HISTORY_STEPS, MIN_TRANSITION_DURATION_MS,
};

#[cfg(test)]
mod tests {
    use cutline_audio::BeatMarker;

    use super::*;

    fn test_project_with_video_and_audio_assets() -> (Project, String, String) {
        let mut project = create_project(
            "Timeline Test",
            Resolution::from_preset(ResolutionPreset::Vertical1080),
            30,
            ProxyConfig::default(),
        )
        .unwrap();

        let video_asset = add_media_asset(
            &mut project,
            MediaKind::Video,
            "clip_a.mp4",
            "/tmp/clip_a.mp4",
            10_000,
            Some(1080),
            Some(1920),
            Some(30.0),
            Vec::new(),
        );
        let audio_asset = add_media_asset(
            &mut project,
            MediaKind::Audio,
            "music.wav",
            "/tmp/music.wav",
            15_000,
            None,
            None,
            None,
            vec![0.2, 0.9, 0.4],
        );

        (project, video_asset, audio_asset)
    }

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
            assert_eq!(project.tracks.len(), 2);
            assert_eq!(project.tracks[0].kind, TrackKind::Video);
            assert_eq!(project.tracks[0].name, "Video 1");
            assert_eq!(project.tracks[1].kind, TrackKind::Audio);
            assert_eq!(project.tracks[1].name, "Audio 1");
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
    fn serialize_and_deserialize_roundtrip_and_step1_backwards_compat() {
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

        // Step 1 legacy JSON without assets/segments/tracks/beats must deserialize cleanly.
        let legacy_json = r#"{
            "meta": {
                "id": "11111111-1111-4111-8111-111111111111",
                "name": "Legacy Project",
                "resolution": { "width": 1080, "height": 1920 },
                "fps": 30,
                "proxy": {
                    "enabled": true,
                    "resolution_preset": "P540",
                    "fps_limit": null,
                    "keyframe_interval_ms": 500,
                    "quality": "Medium"
                },
                "created_at_ms": 1700000000000,
                "updated_at_ms": 1700000000000
            },
            "export_defaults": {
                "format": "Mp4",
                "codec": "H264",
                "bitrate_mode": "Auto",
                "audio_bitrate_kbps": 192
            }
        }"#;
        let legacy = deserialize_project(legacy_json).expect("legacy project should load");
        assert_eq!(legacy.meta.name, "Legacy Project");
        assert!(legacy.tracks.is_empty());
        assert!(legacy.assets.is_empty());
        assert!((legacy.beats.sensitivity - DEFAULT_BEAT_SENSITIVITY).abs() < f32::EPSILON);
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

        let tiny = Resolution::new(256, 256);
        assert!(recommended_bitrate_kbps(tiny, 15, VideoCodec::H265) >= 1_000);
    }

    #[test]
    fn snap_time_snaps_to_nearest_target_within_threshold() {
        let targets = [
            SnapTarget::TimelineStart,
            SnapTarget::Beat(1000),
            SnapTarget::ClipEdge(1080),
            SnapTarget::Playhead(2500),
        ];

        let hit_beat = snap_time(1025, &targets, 40);
        assert_eq!(hit_beat.time_ms, 1000);
        assert_eq!(hit_beat.snapped_to, Some(SnapTarget::Beat(1000)));

        let hit_edge = snap_time(1060, &targets, 40);
        assert_eq!(hit_edge.time_ms, 1080);
        assert_eq!(hit_edge.snapped_to, Some(SnapTarget::ClipEdge(1080)));

        let miss = snap_time(1700, &targets, 40);
        assert_eq!(miss.time_ms, 1700);
        assert_eq!(miss.snapped_to, None);

        assert_eq!(quantize_to_frame(1000, 30), 1000);
    }

    #[test]
    fn move_clip_snaps_to_beats_and_avoids_collisions() {
        let (mut project, video_asset, _) = test_project_with_video_and_audio_assets();
        let video_track_id = project.tracks[0].id.clone();

        project.beats.raw_beats = vec![BeatMarker {
            time_ms: 4000,
            strength: 0.9,
        }];

        // Clip 1 occupies [0..2000]
        let clip1 =
            add_clip_to_track(&mut project, &video_track_id, &video_asset, Some(0), 0, 2000, 1.0)
                .unwrap();
        // Clip 2 occupies [2000..3000]
        let clip2 = add_clip_to_track(
            &mut project,
            &video_track_id,
            &video_asset,
            Some(2000),
            0,
            1000,
            1.0,
        )
        .unwrap();

        // Moving clip2 near beat 4000ms snaps to 4000ms.
        let snap_feedback =
            move_clip(&mut project, &clip2, &video_track_id, 4030, 50, None).unwrap();
        assert!(snap_feedback.snapped);
        assert_eq!(snap_feedback.snap_time_ms, Some(4000));
        assert_eq!(snap_feedback.actual_start_ms, 4000);

        // Trying to move clip2 onto clip1 [0..2000] clamps cleanly to 2000 without overlap.
        let clamp_feedback =
            move_clip(&mut project, &clip2, &video_track_id, 500, 50, None).unwrap();
        assert!(!clamp_feedback.snapped);
        assert_eq!(clamp_feedback.actual_start_ms, 2000);

        let c1 = project.tracks[0].clips.iter().find(|c| c.id == clip1).unwrap();
        let c2 = project.tracks[0].clips.iter().find(|c| c.id == clip2).unwrap();
        assert!(c1.timeline_end_ms() <= c2.timeline_start_ms);
    }

    #[test]
    fn trim_clip_respects_source_bounds_neighbors_and_snapping() {
        let (mut project, video_asset, _) = test_project_with_video_and_audio_assets();
        let video_track_id = project.tracks[0].id.clone();

        project.beats.raw_beats = vec![BeatMarker {
            time_ms: 2500,
            strength: 0.95,
        }];

        // Left clip [0..1000]
        let _left =
            add_clip_to_track(&mut project, &video_track_id, &video_asset, Some(0), 0, 1000, 1.0)
                .unwrap();
        // Target clip [2000..5000] using source [1000..4000]
        let mid = add_clip_to_track(
            &mut project,
            &video_track_id,
            &video_asset,
            Some(2000),
            1000,
            4000,
            1.0,
        )
        .unwrap();

        // Trim start toward beat at 2500ms -> snaps to 2500ms and advances source_in_ms to 1500.
        let fb = trim_clip(&mut project, &mid, TrimEdge::Start, 2520, 40, None).unwrap();
        assert!(fb.snapped);
        assert_eq!(fb.actual_start_ms, 2500);
        let clip_after_start_trim = project.tracks[0].clips.iter().find(|c| c.id == mid).unwrap();
        assert_eq!(clip_after_start_trim.source_in_ms, 1500);
        assert_eq!(clip_after_start_trim.timeline_duration_ms(), 2500);

        // Trim start way left to 0ms -> clamped by left neighbor (1000ms) and source_in=0 (2500 - 1500 = 1000).
        let fb_left = trim_clip(&mut project, &mid, TrimEdge::Start, 0, 40, None).unwrap();
        assert_eq!(fb_left.actual_start_ms, 1000);

        // Trim end beyond asset duration (10000ms) -> clamped to 1000 + 10000 = 11000ms.
        let _fb_end = trim_clip(&mut project, &mid, TrimEdge::End, 25_000, 40, None).unwrap();
        let clip_after_end_trim = project.tracks[0].clips.iter().find(|c| c.id == mid).unwrap();
        assert_eq!(clip_after_end_trim.source_out_ms, 10_000);
        assert_eq!(clip_after_end_trim.timeline_end_ms(), 11_000);
    }

    #[test]
    fn split_delete_and_history_undo_redo_work() {
        let (mut project, video_asset, audio_asset) = test_project_with_video_and_audio_assets();
        let video_track_id = project.tracks[0].id.clone();
        let audio_track_id = project.tracks[1].id.clone();

        // Incompatible track kind check
        let wrong_kind = add_clip_to_track(
            &mut project,
            &video_track_id,
            &audio_asset,
            Some(0),
            0,
            2000,
            1.0,
        );
        assert!(matches!(
            wrong_kind,
            Err(CoreError::IncompatibleTrackKind { .. })
        ));
        assert!(add_clip_to_track(&mut project, &audio_track_id, &audio_asset, Some(0), 0, 2000, 1.0).is_ok());

        let mut history = ProjectHistory::new();
        let clip_id = add_clip_to_track(
            &mut project,
            &video_track_id,
            &video_asset,
            Some(0),
            1000,
            5000,
            1.0,
        )
        .unwrap();

        history.push_snapshot(project.clone());
        let (left_id, right_id) = split_clip(&mut project, &clip_id, 1500).unwrap();
        assert_eq!(project.tracks[0].clips.len(), 2);
        assert_eq!(project.tracks[0].clips[0].id, left_id);
        assert_eq!(project.tracks[0].clips[0].source_in_ms, 1000);
        assert_eq!(project.tracks[0].clips[0].source_out_ms, 2500);
        assert_eq!(project.tracks[0].clips[1].id, right_id);
        assert_eq!(project.tracks[0].clips[1].timeline_start_ms, 1500);
        assert_eq!(project.tracks[0].clips[1].source_in_ms, 2500);
        assert_eq!(project.tracks[0].clips[1].source_out_ms, 5000);

        history.push_snapshot(project.clone());
        delete_clip(&mut project, &right_id).unwrap();
        assert_eq!(project.tracks[0].clips.len(), 1);
        assert!(history.can_undo());
        assert!(!history.can_redo());

        assert!(history.undo(&mut project));
        assert_eq!(project.tracks[0].clips.len(), 2);
        assert!(history.can_redo());

        assert!(history.undo(&mut project));
        assert_eq!(project.tracks[0].clips.len(), 1);
        assert_eq!(project.tracks[0].clips[0].timeline_duration_ms(), 4000);

        assert!(history.redo(&mut project));
        assert_eq!(project.tracks[0].clips.len(), 2);
    }

    #[test]
    fn gesture_transaction_collapses_moves_and_supports_cancel() {
        let (mut project, video_asset, _) = test_project_with_video_and_audio_assets();
        let video_track_id = project.tracks[0].id.clone();

        let clip_id = add_clip_to_track(
            &mut project,
            &video_track_id,
            &video_asset,
            Some(500),
            0,
            2000,
            1.0,
        )
        .unwrap();

        let mut history = ProjectHistory::new();
        history.begin_gesture(project.clone());
        for pos in [700, 900, 1200, 1600] {
            history.ensure_gesture_committed();
            move_clip(&mut project, &clip_id, &video_track_id, pos, 0, None).unwrap();
        }
        assert_eq!(project.tracks[0].clips[0].timeline_start_ms, 1600);
        assert!(history.can_undo());

        // One undo reverts the entire drag sequence back to 500ms.
        assert!(history.undo(&mut project));
        assert_eq!(project.tracks[0].clips[0].timeline_start_ms, 500);
        assert!(!history.can_undo());

        // Gesture cancellation rolls back without leaving an undo step.
        history.begin_gesture(project.clone());
        history.ensure_gesture_committed();
        move_clip(&mut project, &clip_id, &video_track_id, 2400, 0, None).unwrap();
        assert_eq!(project.tracks[0].clips[0].timeline_start_ms, 2400);
        assert!(history.cancel_gesture(&mut project));
        assert_eq!(project.tracks[0].clips[0].timeline_start_ms, 500);
        assert!(!history.can_undo());
    }

    #[test]
    fn duplicate_clip_and_set_clip_speed_avoid_collisions() {
        let (mut project, video_asset, _) = test_project_with_video_and_audio_assets();
        let video_track_id = project.tracks[0].id.clone();

        let c1 = add_clip_to_track(
            &mut project,
            &video_track_id,
            &video_asset,
            Some(0),
            0,
            2000,
            1.0,
        )
        .unwrap();
        let c2 = add_clip_to_track(
            &mut project,
            &video_track_id,
            &video_asset,
            Some(2500),
            0,
            1000,
            1.0,
        )
        .unwrap();

        // Duplicate c1 [0..2000]: 2000..4000 overlaps c2 [2500..3500], so duplicate shifts cleanly after c2.
        let dup_id = duplicate_clip(&mut project, &c1).unwrap();
        let dup = project.tracks[0].clips.iter().find(|c| c.id == dup_id).unwrap();
        assert_eq!(dup.timeline_start_ms, 3500);
        assert_eq!(dup.timeline_duration_ms(), 2000);

        // Slowing c1 to 0.5x doubles duration from 2000ms to 4000ms and shifts c2 & dup without overlap.
        set_clip_speed(&mut project, &c1, 0.5).unwrap();
        let clips = &project.tracks[0].clips;
        assert_eq!(clips[0].id, c1);
        assert_eq!(clips[0].timeline_duration_ms(), 4000);
        assert!(clips[0].timeline_end_ms() <= clips[1].timeline_start_ms);
        assert_eq!(clips[1].id, c2);
        assert!(clips[1].timeline_end_ms() <= clips[2].timeline_start_ms);

        assert!(matches!(
            set_clip_speed(&mut project, &c1, 0.1),
            Err(CoreError::InvalidClipSpeed(_))
        ));
        assert!(matches!(
            set_clip_speed(&mut project, &c1, 5.0),
            Err(CoreError::InvalidClipSpeed(_))
        ));
    }

    #[test]
    fn add_track_and_toggle_mute_work() {
        let (mut project, _, _) = test_project_with_video_and_audio_assets();
        let v2 = add_track(&mut project, TrackKind::Video);
        let a2 = add_track(&mut project, TrackKind::Audio);

        assert_eq!(project.tracks.len(), 4);
        assert_eq!(project.tracks[1].id, v2);
        assert_eq!(project.tracks[1].name, "Video 2");
        assert_eq!(project.tracks[3].id, a2);
        assert_eq!(project.tracks[3].name, "Audio 2");

        assert!(toggle_track_mute(&mut project, &a2).unwrap());
        assert!(!toggle_track_mute(&mut project, &a2).unwrap());
    }

    #[test]
    fn delete_track_enforces_minimum_one_per_kind_and_supports_undo() {
        let (mut project, video_asset, audio_asset) = test_project_with_video_and_audio_assets();
        let v1 = project.tracks[0].id.clone();
        let a1 = project.tracks[1].id.clone();

        // Cannot delete the only Video or Audio track.
        assert_eq!(
            delete_track(&mut project, &v1),
            Err(CoreError::CannotDeleteLastTrack {
                kind: TrackKind::Video
            })
        );
        assert_eq!(
            delete_track(&mut project, &a1),
            Err(CoreError::CannotDeleteLastTrack {
                kind: TrackKind::Audio
            })
        );

        let v2 = add_track(&mut project, TrackKind::Video);
        let a2 = add_track(&mut project, TrackKind::Audio);
        let clip_on_v2 =
            add_clip_to_track(&mut project, &v2, &video_asset, Some(0), 0, 2000, 1.0).unwrap();
        let _clip_on_a2 =
            add_clip_to_track(&mut project, &a2, &audio_asset, Some(0), 0, 2000, 1.0).unwrap();

        let mut history = ProjectHistory::new();
        history.push_snapshot(project.clone());
        delete_track(&mut project, &v2).unwrap();
        assert_eq!(project.tracks.len(), 3);
        assert!(project.tracks.iter().all(|t| t.id != v2));

        // Undo restores the deleted track together with its clips.
        assert!(history.undo(&mut project));
        assert_eq!(project.tracks.len(), 4);
        let restored_v2 = project.tracks.iter().find(|t| t.id == v2).unwrap();
        assert_eq!(restored_v2.clips.len(), 1);
        assert_eq!(restored_v2.clips[0].id, clip_on_v2);

        delete_track(&mut project, &a2).unwrap();
        assert_eq!(project.tracks.len(), 3);
    }

    #[test]
    fn work_area_segments_and_proxy_config_work_and_serialize() {
        let (mut project, video_asset, _) = test_project_with_video_and_audio_assets();
        let v1 = project.tracks[0].id.clone();

        // WorkArea validation and clear
        assert_eq!(
            set_work_area(&mut project, 2000, 2000),
            Err(CoreError::InvalidWorkArea {
                start_ms: 2000,
                end_ms: 2000
            })
        );
        set_work_area(&mut project, 1000, 3500).unwrap();
        assert_eq!(
            project.work_area,
            Some(WorkArea {
                start_ms: 1000,
                end_ms: 3500
            })
        );

        // Segment validation + placement in nearest non-overlapping slot
        assert_eq!(
            add_segment(&mut project, &video_asset, "  ", 0, 1000),
            Err(CoreError::InvalidSegmentName)
        );
        assert!(matches!(
            add_segment(&mut project, &video_asset, "Too long", 0, 15_000),
            Err(CoreError::InvalidSourceRange { .. })
        ));
        let seg_id = add_segment(&mut project, &video_asset, "Clip 1", 1000, 3000).unwrap();
        assert_eq!(project.segments.len(), 1);

        // Existing clip occupies [0..1500]; placing segment at 500ms resolves cleanly to 1500ms.
        add_clip_to_track(&mut project, &v1, &video_asset, Some(0), 0, 1500, 1.0).unwrap();
        let placed_id = add_segment_to_timeline(&mut project, &seg_id, &v1, 500).unwrap();
        let placed = project.tracks[0]
            .clips
            .iter()
            .find(|c| c.id == placed_id)
            .unwrap();
        assert_eq!(placed.timeline_start_ms, 1500);
        assert_eq!(placed.source_in_ms, 1000);
        assert_eq!(placed.source_out_ms, 3000);

        // Proxy path & config updates
        set_asset_proxy_path(&mut project, &video_asset, Some("/tmp/proxy.mp4".into())).unwrap();
        assert_eq!(
            project.assets[0].proxy_path.as_deref(),
            Some("/tmp/proxy.mp4")
        );
        update_proxy_config(
            &mut project,
            ProxyConfig {
                enabled: false,
                resolution_preset: ProxyResolution::P720,
                fps_limit: Some(30),
                keyframe_interval_ms: 500,
                quality: ProxyQuality::High,
            },
        )
        .unwrap();
        assert!(!project.meta.proxy.enabled);

        let json = serialize_project(&project).unwrap();
        let roundtrip = deserialize_project(&json).unwrap();
        assert_eq!(roundtrip.work_area, project.work_area);
        assert_eq!(roundtrip.segments, project.segments);

        delete_segment(&mut project, &seg_id).unwrap();
        assert!(project.segments.is_empty());
        clear_work_area(&mut project);
        assert_eq!(project.work_area, None);
    }

    #[test]
    fn effects_catalog_index_and_all_manifests_are_valid() {
        use std::fs;
        use std::path::Path;

        let catalog_root = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("..")
            .join("..")
            .join("effects-catalog");
        let index_path = catalog_root.join("index.json");
        let index_json = fs::read_to_string(&index_path)
            .unwrap_or_else(|e| panic!("failed to read {}: {e}", index_path.display()));
        let catalog = parse_catalog_index(&index_json).expect("index.json must parse cleanly");

        assert_eq!(catalog.packages.len(), 23);
        let effect_count = catalog
            .packages
            .iter()
            .filter(|p| p.kind == EffectKind::Effect)
            .count();
        let transition_count = catalog
            .packages
            .iter()
            .filter(|p| p.kind == EffectKind::Transition)
            .count();
        assert_eq!(effect_count, 11);
        assert_eq!(transition_count, 12);

        for entry in &catalog.packages {
            let mut total_bytes = 0_u64;
            for rel_file in &entry.files {
                let full_path = catalog_root.join(rel_file);
                let meta = fs::metadata(&full_path).unwrap_or_else(|e| {
                    panic!("missing catalog file {}: {e}", full_path.display())
                });
                assert!(meta.len() > 0, "file {} must not be empty", rel_file);
                total_bytes += meta.len();
            }
            assert_eq!(
                entry.size_bytes, total_bytes,
                "size_bytes mismatch for {}",
                entry.id
            );

            let manifest_path = catalog_root
                .join("effects")
                .join(&entry.id)
                .join("manifest.toml");
            let manifest_toml = fs::read_to_string(&manifest_path)
                .unwrap_or_else(|e| panic!("missing {}: {e}", manifest_path.display()));
            let manifest = parse_effect_manifest(&manifest_toml)
                .unwrap_or_else(|e| panic!("invalid manifest {}: {e}", entry.id));

            assert_eq!(manifest.id, entry.id);
            assert_eq!(manifest.name, entry.name);
            assert_eq!(manifest.kind, entry.kind);
            assert_eq!(manifest.version, entry.version);
            assert_eq!(manifest.category, entry.category);
            assert_eq!(manifest.description, entry.description);
            assert!(!manifest.params.is_empty());

            let glsl_path = catalog_root
                .join("effects")
                .join(&entry.id)
                .join(&manifest.shader_glsl);
            let glsl_src = fs::read_to_string(&glsl_path).expect("shader.glsl must exist");
            assert!(glsl_src.contains("#version 300 es"));
            assert!(glsl_src.contains("uTexSampler"));
            assert!(glsl_src.contains("outColor"));

            let wgsl_path = catalog_root
                .join("effects")
                .join(&entry.id)
                .join(&manifest.shader_wgsl);
            let wgsl_src = fs::read_to_string(&wgsl_path).expect("shader.wgsl must exist");
            assert!(wgsl_src.contains("@fragment"));
        }
    }

    #[test]
    fn parse_effect_manifest_and_catalog_reject_invalid_inputs() {
        let bad_toml = r#"
id = "broken"
name = "Broken"
kind = "effect"
version = "1.0.0"
category = "Test"
description = "Bad range"
shader_glsl = "shader.glsl"
shader_wgsl = "shader.wgsl"

[[params]]
key = "amount"
label = "Amount"
default = 2.0
min = 0.0
max = 1.0
step = 0.1
"#;
        assert!(matches!(
            parse_effect_manifest(bad_toml),
            Err(CoreError::InvalidEffectManifest(_))
        ));

        let dup_catalog = r#"{
            "schema_version": 1,
            "packages": [
                { "id": "a", "name": "A", "kind": "effect", "description": "d", "version": "1.0.0", "size_bytes": 10, "files": ["f"], "category": "c" },
                { "id": "a", "name": "B", "kind": "effect", "description": "d", "version": "1.0.0", "size_bytes": 10, "files": ["f"], "category": "c" }
            ]
        }"#;
        assert!(matches!(
            parse_catalog_index(dup_catalog),
            Err(CoreError::InvalidCatalogIndex(_))
        ));
    }

    #[test]
    fn clip_effects_and_transitions_crud_clamping_and_undo_work() {
        use std::collections::BTreeMap;

        let (mut project, video_asset, _) = test_project_with_video_and_audio_assets();
        let v1 = project.tracks[0].id.clone();
        let clip_id =
            add_clip_to_track(&mut project, &v1, &video_asset, Some(0), 0, 2000, 1.0).unwrap();

        let mut history = ProjectHistory::new();
        history.push_snapshot(project.clone());

        let mut defaults = BTreeMap::new();
        defaults.insert("exposure".to_string(), 0.25);
        defaults.insert("contrast".to_string(), 1.1);
        let inst_id = add_clip_effect(&mut project, &clip_id, "color-basic", defaults).unwrap();
        assert_eq!(project.tracks[0].clips[0].effects.len(), 1);
        assert!(project.tracks[0].clips[0].effects[0].enabled);

        history.push_snapshot(project.clone());
        let enabled = toggle_clip_effect(&mut project, &clip_id, &inst_id).unwrap();
        assert!(!enabled);
        assert!(!project.tracks[0].clips[0].effects[0].enabled);

        history.push_snapshot(project.clone());
        set_clip_effect_param(&mut project, &clip_id, &inst_id, "exposure", 0.85).unwrap();
        assert!(
            (project.tracks[0].clips[0].effects[0].params["exposure"] - 0.85).abs() < 0.0001
        );
        assert!(matches!(
            set_clip_effect_param(&mut project, &clip_id, &inst_id, "exposure", f32::NAN),
            Err(CoreError::InvalidEffectParam { .. })
        ));

        // Transition duration clamped to [50 .. clip_duration / 2] = [50 .. 1000]
        history.push_snapshot(project.clone());
        let mut tr_params = BTreeMap::new();
        tr_params.insert("intensity".to_string(), 0.9);
        set_clip_transition_in(&mut project, &clip_id, "flash-white", 5000, tr_params).unwrap();
        assert_eq!(
            project.tracks[0].clips[0]
                .transition_in
                .as_ref()
                .unwrap()
                .duration_ms,
            1000
        );

        set_clip_transition_in(&mut project, &clip_id, "flash-white", 10, BTreeMap::new())
            .unwrap();
        assert_eq!(
            project.tracks[0].clips[0]
                .transition_in
                .as_ref()
                .unwrap()
                .duration_ms,
            50
        );

        // Serialization roundtrip preserves effects and transitions
        let json = serialize_project(&project).unwrap();
        let reloaded = deserialize_project(&json).unwrap();
        assert_eq!(reloaded.tracks[0].clips[0].effects.len(), 1);
        assert_eq!(
            reloaded.tracks[0].clips[0]
                .transition_in
                .as_ref()
                .unwrap()
                .transition_id,
            "flash-white"
        );

        // Clear transition & remove effect, then Undo back
        history.push_snapshot(project.clone());
        clear_clip_transition_in(&mut project, &clip_id).unwrap();
        assert!(project.tracks[0].clips[0].transition_in.is_none());

        history.push_snapshot(project.clone());
        remove_clip_effect(&mut project, &clip_id, &inst_id).unwrap();
        assert!(project.tracks[0].clips[0].effects.is_empty());

        assert!(history.undo(&mut project));
        assert_eq!(project.tracks[0].clips[0].effects.len(), 1);
        assert!(history.undo(&mut project));
        assert!(project.tracks[0].clips[0].transition_in.is_some());
    }

    #[test]
    fn clip_transform_clamp_reset_backwards_compat_and_undo_work() {
        let (mut project, video_asset, _) = test_project_with_video_and_audio_assets();
        let v1 = project.tracks[0].id.clone();
        let clip_id =
            add_clip_to_track(&mut project, &v1, &video_asset, Some(0), 0, 4000, 1.0).unwrap();

        assert!(project.tracks[0].clips[0].transform.is_identity());

        // Old .cutline.json without "transform" key deserializes cleanly with identity defaults
        let legacy_json = serialize_project(&project)
            .unwrap()
            .replace(",\n          \"transform\": {\n            \"offset_x\": 0.0,\n            \"offset_y\": 0.0,\n            \"scale\": 1.0,\n            \"rotation_deg\": 0.0,\n            \"opacity\": 1.0\n          }", "");
        let parsed_legacy = deserialize_project(&legacy_json).unwrap();
        assert!(parsed_legacy.tracks[0].clips[0].transform.is_identity());

        let mut history = ProjectHistory::new();
        history.push_snapshot(project.clone());

        // Out-of-range finite values are clamped to supported bounds
        let clamped = set_clip_transform(
            &mut project,
            &clip_id,
            ClipTransform {
                offset_x: 9.0,
                offset_y: -9.0,
                scale: 0.01,
                rotation_deg: 720.0,
                opacity: 2.5,
            },
        )
        .unwrap();
        assert_eq!(clamped.offset_x, MAX_TRANSFORM_OFFSET);
        assert_eq!(clamped.offset_y, MIN_TRANSFORM_OFFSET);
        assert_eq!(clamped.scale, MIN_TRANSFORM_SCALE);
        assert_eq!(clamped.rotation_deg, MAX_TRANSFORM_ROTATION_DEG);
        assert_eq!(clamped.opacity, MAX_TRANSFORM_OPACITY);
        assert!(!project.tracks[0].clips[0].transform.is_identity());

        // Non-finite transform values are rejected
        assert!(matches!(
            set_clip_transform(
                &mut project,
                &clip_id,
                ClipTransform {
                    offset_x: f32::NAN,
                    ..ClipTransform::default()
                }
            ),
            Err(CoreError::InvalidEffectParam { .. })
        ));

        // Duplicate preserves transform, reset restores identity, Undo/Redo restores values
        let dup_id = duplicate_clip(&mut project, &clip_id).unwrap();
        assert_eq!(project.tracks[0].clips[1].transform, clamped);

        history.push_snapshot(project.clone());
        reset_clip_transform(&mut project, &clip_id).unwrap();
        assert!(project.tracks[0].clips[0].transform.is_identity());

        assert!(history.undo(&mut project));
        assert_eq!(project.tracks[0].clips[0].transform, clamped);
        assert!(history.redo(&mut project));
        assert!(project.tracks[0].clips[0].transform.is_identity());
        assert_eq!(
            project.tracks[0].clips.iter().find(|c| c.id == dup_id).unwrap().transform,
            clamped
        );
    }

    #[test]
    fn bezier_curve_solver_and_keyframe_interpolation_are_accurate() {
        use std::collections::BTreeMap;

        // Endpoint guarantees and cubic bezier analytical midpoint (symmetric curve passes through (0.5, 0.5))
        assert_eq!(evaluate_curve(&EasingCurve::Linear, 0.0), 0.0);
        assert_eq!(evaluate_curve(&EasingCurve::Linear, 1.0), 1.0);
        assert!((evaluate_curve(&EasingCurve::Linear, 0.37) - 0.37).abs() < 1e-5);
        assert!((solve_cubic_bezier(0.42, 0.0, 0.58, 1.0, 0.5) - 0.5).abs() < 1e-4);

        // EaseOut rises faster than Linear in the first half; EaseIn stays lower than Linear
        assert!(evaluate_curve(&EasingCurve::EaseOut, 0.25) > 0.25);
        assert!(evaluate_curve(&EasingCurve::EaseIn, 0.25) < 0.25);
        assert!(evaluate_curve(&EasingCurve::EaseOutExpo, 0.2) > 0.7);
        assert!(evaluate_curve(&EasingCurve::EaseInExpo, 0.2) < 0.05);
        assert!(evaluate_curve(&EasingCurve::Overshoot, 0.7) > 1.0);

        // Empty, single-key, before-first, after-last, and multi-key interpolation
        let empty = KeyframeTrack {
            property: KF_SCALE.to_string(),
            points: vec![],
        };
        assert!((evaluate_track(&empty, 500, 1.25) - 1.25).abs() < 1e-5);

        let single = KeyframeTrack {
            property: KF_SCALE.to_string(),
            points: vec![Keyframe {
                time_ms: 800,
                value: 2.0,
                easing: EasingCurve::Linear,
            }],
        };
        assert!((evaluate_track(&single, 0, 1.0) - 2.0).abs() < 1e-5);
        assert!((evaluate_track(&single, 3000, 1.0) - 2.0).abs() < 1e-5);

        let (mut project, video_asset, _) = test_project_with_video_and_audio_assets();
        let v1 = project.tracks[0].id.clone();
        let clip_id =
            add_clip_to_track(&mut project, &v1, &video_asset, Some(0), 0, 2000, 1.0).unwrap();

        let fx_inst = add_clip_effect(&mut project, &clip_id, "color-basic", BTreeMap::from([("exposure".to_string(), 0.0)])).unwrap();
        let fx_prop = effect_param_key(&fx_inst, "exposure");

        upsert_keyframe(&mut project, &clip_id, KF_SCALE, 0, 1.0, EasingCurve::Linear).unwrap();
        upsert_keyframe(&mut project, &clip_id, KF_SCALE, 1000, 2.0, EasingCurve::EaseOut).unwrap();
        // Upsert within +/- 20ms merges cleanly onto existing 1000ms keyframe
        upsert_keyframe(&mut project, &clip_id, KF_SCALE, 1015, 3.0, EasingCurve::Linear).unwrap();
        assert_eq!(project.tracks[0].clips[0].keyframes[0].points.len(), 2);

        upsert_keyframe(&mut project, &clip_id, &fx_prop, 0, 0.0, EasingCurve::Linear).unwrap();
        upsert_keyframe(&mut project, &clip_id, &fx_prop, 1000, 0.8, EasingCurve::Linear).unwrap();

        let mid = evaluate_clip_at(&project, &clip_id, 500).unwrap();
        assert!((mid.transform.scale - 2.0).abs() < 1e-3);
        assert!((mid.effect_params[&fx_prop] - 0.4).abs() < 1e-3);

        // Before first key and after last key clamp to endpoints
        let after = evaluate_clip_at(&project, &clip_id, 1800).unwrap();
        assert!((after.transform.scale - 3.0).abs() < 1e-4);

        // Set easing curve & delete point
        set_keyframe_easing(
            &mut project,
            &clip_id,
            KF_SCALE,
            0,
            EasingCurve::CubicBezier {
                x1: 0.1,
                y1: 0.9,
                x2: 0.2,
                y2: 1.0,
            },
        )
        .unwrap();
        let steep = evaluate_clip_at(&project, &clip_id, 250).unwrap();
        assert!(steep.transform.scale > 2.2);

        assert!(delete_keyframe(&mut project, &clip_id, KF_SCALE, 1005).unwrap());
        assert_eq!(project.tracks[0].clips[0].keyframes[0].points.len(), 1);
    }

    #[test]
    fn speed_ramping_reverse_and_freeze_frame_work_accurately() {
        // Constant 2x curve via SpeedPoint equals span / 2
        let two_x = vec![
            SpeedPoint {
                source_progress: 0.0,
                speed: 2.0,
            },
            SpeedPoint {
                source_progress: 1.0,
                speed: 2.0,
            },
        ];
        assert_eq!(compute_ramp_duration_ms(4000, 1.0, Some(&two_x)), 2000);

        // Linearly ramping curve round-trips source <-> timeline accurately
        let ramp = vec![
            SpeedPoint {
                source_progress: 0.0,
                speed: 0.5,
            },
            SpeedPoint {
                source_progress: 0.5,
                speed: 2.0,
            },
            SpeedPoint {
                source_progress: 1.0,
                speed: 4.0,
            },
        ];
        let total_tl = compute_ramp_duration_ms(6000, 1.0, Some(&ramp));
        assert!(total_tl > 2500 && total_tl < 7000);
        let src_mid = map_timeline_to_source_offset_ms(total_tl / 2, 6000, 1.0, Some(&ramp), false);
        let tl_back = map_forward_source_to_timeline_ms(src_mid, 6000, 1.0, Some(&ramp));
        assert!(tl_back.abs_diff(total_tl / 2) <= 2);

        // Reverse flips source offset endpoints
        assert_eq!(
            map_timeline_to_source_offset_ms(0, 6000, 1.0, Some(&ramp), true),
            6000
        );
        assert_eq!(
            map_timeline_to_source_offset_ms(total_tl, 6000, 1.0, Some(&ramp), true),
            0
        );

        let (mut project, video_asset, _) = test_project_with_video_and_audio_assets();
        let v1 = project.tracks[0].id.clone();
        let c1 = add_clip_to_track(&mut project, &v1, &video_asset, Some(0), 0, 4000, 1.0).unwrap();
        let _c2 =
            add_clip_to_track(&mut project, &v1, &video_asset, Some(4000), 0, 2000, 1.0).unwrap();

        // Applying Bullet preset updates duration and prevents collision with c2
        apply_speed_preset(&mut project, &c1, SpeedPreset::Bullet).unwrap();
        let c1_end = project.tracks[0].clips[0].timeline_end_ms();
        assert!(c1_end <= project.tracks[0].clips[1].timeline_start_ms);

        // Reversed split preserves seamless source continuity across left/right
        set_clip_reversed(&mut project, &c1, true).unwrap();
        let split_at = c1_end / 2;
        let (_left_id, right_id) = split_clip(&mut project, &c1, split_at).unwrap();
        let left_clip = project.tracks[0].clips[0].clone();
        let right_clip = project.tracks[0].clips[1].clone();
        assert_eq!(right_clip.id, right_id);
        assert!(left_clip.reversed && right_clip.reversed);
        assert_eq!(left_clip.source_in_ms, right_clip.source_out_ms);

        // Freeze frame splits & inserts still image without overlapping neighbors
        let freeze_id = insert_freeze_frame(
            &mut project,
            &right_id,
            right_clip.timeline_start_ms + 500,
            "/tmp/freeze.png",
            2000,
        )
        .unwrap();
        let v_clips = &project.tracks[0].clips;
        assert!(v_clips.iter().any(|c| c.id == freeze_id && c.timeline_duration_ms() == 2000));
        for pair in v_clips.windows(2) {
            assert!(pair[0].timeline_end_ms() <= pair[1].timeline_start_ms);
        }
        assert!(project.assets.iter().any(|a| a.is_still_image));
    }
}
