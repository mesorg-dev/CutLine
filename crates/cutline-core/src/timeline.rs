use std::collections::{BTreeMap, VecDeque};

use uuid::Uuid;

use crate::error::CoreError;
use crate::keyframes::{
    delete_track_point, evaluate_clip_state, upsert_track_point, EasingCurve, EvaluatedClipState,
    KeyframeTrack,
};
use crate::models::{
    ClipSegment, ClipTransform, EffectInstance, MediaAsset, MediaKind, Project, ProxyConfig,
    TimelineClip, Track, TrackKind, TransitionRef, WorkArea, MAX_CLIP_SPEED, MAX_EDIT_CLIP_SPEED,
    MIN_CLIP_SPEED, MIN_EDIT_CLIP_SPEED,
};
use crate::project::{now_epoch_ms, validate_proxy_config};
use crate::speed::{
    map_timeline_to_source_offset_ms, normalize_speed_points, split_speed_ramp_at, SpeedPoint,
    SpeedPreset, MAX_FREEZE_DURATION_MS, MAX_SPEED_RAMP, MIN_FREEZE_DURATION_MS, MIN_SPEED_RAMP,
};

pub const MAX_HISTORY_STEPS: usize = 50;
pub const MIN_TRANSITION_DURATION_MS: u64 = 50;
const MAX_ABS_EFFECT_PARAM: f32 = 10_000.0;

/// Magnetic snap target on the timeline.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SnapTarget {
    Beat(u64),
    ClipEdge(u64),
    Playhead(u64),
    TimelineStart,
}

impl SnapTarget {
    /// Returns the timeline timestamp represented by this snap target.
    pub const fn time_ms(&self) -> u64 {
        match *self {
            Self::Beat(ms) | Self::ClipEdge(ms) | Self::Playhead(ms) => ms,
            Self::TimelineStart => 0,
        }
    }
}

/// Output of snapping a raw timeline timestamp against candidate targets.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SnapResult {
    pub time_ms: u64,
    pub snapped_to: Option<SnapTarget>,
}

/// Which boundary of a clip is being trimmed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TrimEdge {
    Start,
    End,
}

/// Feedback returned by move and trim operations so the UI can trigger haptics or snap guides.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct EditFeedback {
    pub snapped: bool,
    pub snap_time_ms: Option<u64>,
    pub actual_start_ms: u64,
}

#[derive(Debug, Clone)]
struct PendingGesture {
    snapshot: Project,
    prev_redo: Vec<Project>,
    committed_to_undo: bool,
}

/// Undo/redo snapshot history holding up to [`MAX_HISTORY_STEPS`] states.
#[derive(Debug, Clone, Default)]
pub struct ProjectHistory {
    undo_stack: VecDeque<Project>,
    redo_stack: Vec<Project>,
    pending_gesture: Option<PendingGesture>,
}

impl ProjectHistory {
    /// Creates an empty project edit history.
    pub fn new() -> Self {
        Self::default()
    }

    /// Saves a pre-mutation project snapshot and clears the redo stack.
    pub fn push_snapshot(&mut self, snapshot: Project) {
        self.pending_gesture = None;
        self.redo_stack.clear();
        if self.undo_stack.len() >= MAX_HISTORY_STEPS {
            self.undo_stack.pop_front();
        }
        self.undo_stack.push_back(snapshot);
    }

    /// Starts a multi-step gesture transaction (drag/trim) whose intermediate moves collapse into one Undo step.
    pub fn begin_gesture(&mut self, current: Project) {
        self.pending_gesture = Some(PendingGesture {
            snapshot: current,
            prev_redo: self.redo_stack.clone(),
            committed_to_undo: false,
        });
    }

    /// Commits the pending gesture's initial snapshot to the Undo stack once a mutation actually occurs.
    pub fn ensure_gesture_committed(&mut self) {
        if let Some(gesture) = self.pending_gesture.as_mut() {
            if !gesture.committed_to_undo {
                self.redo_stack.clear();
                if self.undo_stack.len() >= MAX_HISTORY_STEPS {
                    self.undo_stack.pop_front();
                }
                self.undo_stack.push_back(gesture.snapshot.clone());
                gesture.committed_to_undo = true;
            }
        }
    }

    /// Rolls back `current` to the snapshot captured in [`Self::begin_gesture`].
    pub fn cancel_gesture(&mut self, current: &mut Project) -> bool {
        let Some(gesture) = self.pending_gesture.take() else {
            return false;
        };
        if gesture.committed_to_undo {
            self.undo_stack.pop_back();
            self.redo_stack = gesture.prev_redo;
        }
        *current = gesture.snapshot;
        true
    }

    /// Restores the previous snapshot, pushing `current` onto the redo stack.
    pub fn undo(&mut self, current: &mut Project) -> bool {
        self.pending_gesture = None;
        let Some(previous) = self.undo_stack.pop_back() else {
            return false;
        };
        let redo_snapshot = std::mem::replace(current, previous);
        self.redo_stack.push(redo_snapshot);
        true
    }

    /// Re-applies the most recently undone snapshot.
    pub fn redo(&mut self, current: &mut Project) -> bool {
        self.pending_gesture = None;
        let Some(next) = self.redo_stack.pop() else {
            return false;
        };
        let undo_snapshot = std::mem::replace(current, next);
        if self.undo_stack.len() >= MAX_HISTORY_STEPS {
            self.undo_stack.pop_front();
        }
        self.undo_stack.push_back(undo_snapshot);
        true
    }

    pub fn can_undo(&self) -> bool {
        !self.undo_stack.is_empty()
    }

    pub fn can_redo(&self) -> bool {
        !self.redo_stack.is_empty()
    }
}

/// Rounds a timestamp in milliseconds to the nearest frame boundary for the given FPS.
pub fn quantize_to_frame(ms: u64, fps: u32) -> u64 {
    let safe_fps = fps.max(1) as f64;
    let frame_idx = ((ms as f64 * safe_fps) / 1000.0).round();
    ((frame_idx * 1000.0) / safe_fps).round() as u64
}

/// Duration of a single frame in milliseconds (at least 1 ms).
pub fn frame_duration_ms(fps: u32) -> u64 {
    (1000.0 / fps.max(1) as f64).round().max(1.0) as u64
}

/// Snaps `raw_ms` to the closest target within `threshold_ms` (disabled when `threshold_ms == 0`).
pub fn snap_time(raw_ms: u64, targets: &[SnapTarget], threshold_ms: u64) -> SnapResult {
    if threshold_ms == 0 {
        return SnapResult {
            time_ms: raw_ms,
            snapped_to: None,
        };
    }

    let mut best: Option<(u64, SnapTarget)> = None;

    for &target in targets {
        let dist = raw_ms.abs_diff(target.time_ms());
        if dist <= threshold_ms {
            match best {
                None => best = Some((dist, target)),
                Some((best_dist, _)) if dist < best_dist => best = Some((dist, target)),
                _ => {}
            }
        }
    }

    match best {
        Some((_, target)) => SnapResult {
            time_ms: target.time_ms(),
            snapped_to: Some(target),
        },
        None => SnapResult {
            time_ms: raw_ms,
            snapped_to: None,
        },
    }
}

/// Registers a media asset on the project and returns its generated UUID.
#[allow(clippy::too_many_arguments)]
pub fn add_media_asset(
    project: &mut Project,
    kind: MediaKind,
    display_name: impl Into<String>,
    source_path: impl Into<String>,
    duration_ms: u64,
    width: Option<u32>,
    height: Option<u32>,
    fps: Option<f32>,
    waveform_peaks: Vec<f32>,
) -> String {
    let id = Uuid::new_v4().to_string();
    project.assets.push(MediaAsset {
        id: id.clone(),
        kind,
        display_name: display_name.into(),
        source_path: source_path.into(),
        proxy_path: None,
        duration_ms: duration_ms.max(1),
        width,
        height,
        fps,
        waveform_peaks,
        is_still_image: false,
    });
    project.meta.updated_at_ms = now_epoch_ms();
    id
}

/// Updates cached waveform peaks on an existing [`MediaAsset`].
pub fn set_asset_waveform_peaks(
    project: &mut Project,
    asset_id: &str,
    waveform_peaks: Vec<f32>,
) -> Result<(), CoreError> {
    let asset = project
        .assets
        .iter_mut()
        .find(|a| a.id == asset_id)
        .ok_or_else(|| CoreError::AssetNotFound(asset_id.to_string()))?;
    asset.waveform_peaks = waveform_peaks;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Appends a new Video or Audio track grouped with existing tracks of the same kind.
pub fn add_track(project: &mut Project, kind: TrackKind) -> String {
    let count = project.tracks.iter().filter(|t| t.kind == kind).count();
    let name = match kind {
        TrackKind::Video => format!("Video {}", count + 1),
        TrackKind::Audio => format!("Audio {}", count + 1),
    };
    let id = Uuid::new_v4().to_string();
    let track = Track {
        id: id.clone(),
        kind,
        name,
        muted: false,
        locked: false,
        clips: Vec::new(),
    };

    let insert_idx = project
        .tracks
        .iter()
        .rposition(|t| t.kind == kind)
        .map(|idx| idx + 1)
        .unwrap_or_else(|| match kind {
            TrackKind::Video => 0,
            TrackKind::Audio => project.tracks.len(),
        });
    project.tracks.insert(insert_idx, track);
    project.meta.updated_at_ms = now_epoch_ms();
    id
}

/// Toggles the mute flag on a track and returns the updated state.
pub fn toggle_track_mute(project: &mut Project, track_id: &str) -> Result<bool, CoreError> {
    let track = project
        .tracks
        .iter_mut()
        .find(|t| t.id == track_id)
        .ok_or_else(|| CoreError::TrackNotFound(track_id.to_string()))?;
    track.muted = !track.muted;
    let muted = track.muted;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(muted)
}

/// Deletes an additional track if at least one track of the same [`TrackKind`] remains.
pub fn delete_track(project: &mut Project, track_id: &str) -> Result<(), CoreError> {
    let idx = project
        .tracks
        .iter()
        .position(|t| t.id == track_id)
        .ok_or_else(|| CoreError::TrackNotFound(track_id.to_string()))?;

    let track = &project.tracks[idx];
    if track.locked {
        return Err(CoreError::TrackLocked(track_id.to_string()));
    }

    let kind = track.kind;
    let same_kind_count = project.tracks.iter().filter(|t| t.kind == kind).count();
    if same_kind_count <= 1 {
        return Err(CoreError::CannotDeleteLastTrack { kind });
    }

    project.tracks.remove(idx);
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Adds a new clip to `track_id`, shifting past collisions if `requested_start_ms` overlaps.
pub fn add_clip_to_track(
    project: &mut Project,
    track_id: &str,
    asset_id: &str,
    requested_start_ms: Option<u64>,
    source_in_ms: u64,
    source_out_ms: u64,
    speed: f32,
) -> Result<String, CoreError> {
    if !speed.is_finite() || !(MIN_CLIP_SPEED..=MAX_CLIP_SPEED).contains(&speed) {
        return Err(CoreError::InvalidClipSpeed(speed));
    }

    let asset = project
        .assets
        .iter()
        .find(|a| a.id == asset_id)
        .cloned()
        .ok_or_else(|| CoreError::AssetNotFound(asset_id.to_string()))?;

    if source_out_ms <= source_in_ms || source_out_ms > asset.duration_ms {
        return Err(CoreError::InvalidSourceRange {
            source_in_ms,
            source_out_ms,
            asset_duration_ms: asset.duration_ms,
        });
    }

    let track = project
        .tracks
        .iter_mut()
        .find(|t| t.id == track_id)
        .ok_or_else(|| CoreError::TrackNotFound(track_id.to_string()))?;

    if track.locked {
        return Err(CoreError::TrackLocked(track_id.to_string()));
    }

    if !is_kind_compatible(asset.kind, track.kind) {
        return Err(CoreError::IncompatibleTrackKind {
            track_id: track_id.to_string(),
        });
    }

    track.clips.sort_by_key(|c| c.timeline_start_ms);

    let clip_id = Uuid::new_v4().to_string();
    let mut clip = TimelineClip {
        id: clip_id.clone(),
        asset_id: asset_id.to_string(),
        timeline_start_ms: 0,
        source_in_ms,
        source_out_ms,
        speed,
        speed_ramp: None,
        reversed: false,
        transition_in: None,
        effects: Vec::new(),
        transform: ClipTransform::default(),
        keyframes: Vec::new(),
    };
    let duration_ms = clip.timeline_duration_ms();

    let start_ms = match requested_start_ms {
        None => track
            .clips
            .iter()
            .map(TimelineClip::timeline_end_ms)
            .max()
            .unwrap_or(0),
        Some(req) => resolve_forward_collision(&track.clips, req, duration_ms),
    };

    clip.timeline_start_ms = start_ms;
    track.clips.push(clip);
    track.clips.sort_by_key(|c| c.timeline_start_ms);
    project.meta.updated_at_ms = now_epoch_ms();

    Ok(clip_id)
}

/// Moves a clip in time and optionally across compatible tracks with magnetic snapping and collision clamping.
pub fn move_clip(
    project: &mut Project,
    clip_id: &str,
    target_track_id: &str,
    requested_start_ms: u64,
    snap_threshold_ms: u64,
    playhead_ms: Option<u64>,
) -> Result<EditFeedback, CoreError> {
    let (src_track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    let target_track_idx = project
        .tracks
        .iter()
        .position(|t| t.id == target_track_id)
        .ok_or_else(|| CoreError::TrackNotFound(target_track_id.to_string()))?;

    let src_track = &project.tracks[src_track_idx];
    let target_track = &project.tracks[target_track_idx];

    if src_track.locked {
        return Err(CoreError::TrackLocked(src_track.id.clone()));
    }
    if target_track.locked {
        return Err(CoreError::TrackLocked(target_track.id.clone()));
    }
    if src_track.kind != target_track.kind {
        return Err(CoreError::IncompatibleTrackKind {
            track_id: target_track.id.clone(),
        });
    }

    let targets = collect_snap_targets(project, Some(clip_id), None, playhead_ms);
    let snap_res = snap_time(requested_start_ms, &targets, snap_threshold_ms);

    let clip_duration = project.tracks[src_track_idx].clips[clip_idx].timeline_duration_ms();
    let other_clips: Vec<TimelineClip> = project.tracks[target_track_idx]
        .clips
        .iter()
        .filter(|c| c.id != clip_id)
        .cloned()
        .collect();

    let actual_start_ms =
        find_nearest_non_overlapping_start(&other_clips, snap_res.time_ms, clip_duration);

    let mut moved_clip = project.tracks[src_track_idx].clips.remove(clip_idx);
    moved_clip.timeline_start_ms = actual_start_ms;
    project.tracks[target_track_idx].clips.push(moved_clip);
    project.tracks[target_track_idx]
        .clips
        .sort_by_key(|c| c.timeline_start_ms);
    project.meta.updated_at_ms = now_epoch_ms();

    let snapped = snap_res.snapped_to.is_some() && actual_start_ms == snap_res.time_ms;
    Ok(EditFeedback {
        snapped,
        snap_time_ms: if snapped { Some(actual_start_ms) } else { None },
        actual_start_ms,
    })
}

/// Trims the start or end edge of a clip while respecting source bounds, neighbors, 1-frame minimum, and snapping.
pub fn trim_clip(
    project: &mut Project,
    clip_id: &str,
    edge: TrimEdge,
    requested_ms: u64,
    snap_threshold_ms: u64,
    playhead_ms: Option<u64>,
) -> Result<EditFeedback, CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }

    let min_duration_ms = frame_duration_ms(project.meta.fps);
    let clip_snapshot = project.tracks[track_idx].clips[clip_idx].clone();
    let asset_duration_ms = project
        .assets
        .iter()
        .find(|a| a.id == clip_snapshot.asset_id)
        .map(|a| a.duration_ms)
        .ok_or_else(|| CoreError::AssetNotFound(clip_snapshot.asset_id.clone()))?;

    let speed = if clip_snapshot.speed_ramp.is_some() {
        let span = clip_snapshot
            .source_out_ms
            .saturating_sub(clip_snapshot.source_in_ms) as f64;
        let dur = clip_snapshot.timeline_duration_ms().max(1) as f64;
        (span / dur).clamp(MIN_SPEED_RAMP as f64, MAX_SPEED_RAMP as f64)
    } else {
        clip_snapshot
            .speed
            .clamp(MIN_CLIP_SPEED, MAX_CLIP_SPEED) as f64
    };
    let old_start = clip_snapshot.timeline_start_ms;
    let old_end = clip_snapshot.timeline_end_ms();

    let mut sorted_others: Vec<TimelineClip> = project.tracks[track_idx]
        .clips
        .iter()
        .filter(|c| c.id != clip_id)
        .cloned()
        .collect();
    sorted_others.sort_by_key(|c| c.timeline_start_ms);

    let left_neighbor_end = sorted_others
        .iter()
        .filter(|c| c.timeline_end_ms() <= old_start)
        .map(TimelineClip::timeline_end_ms)
        .max()
        .unwrap_or(0);

    let right_neighbor_start = sorted_others
        .iter()
        .filter(|c| c.timeline_start_ms >= old_end)
        .map(|c| c.timeline_start_ms)
        .min()
        .unwrap_or(u64::MAX);

    let targets = collect_snap_targets(project, None, Some((clip_id, edge)), playhead_ms);
    let snap_res = snap_time(requested_ms, &targets, snap_threshold_ms);

    let feedback = match edge {
        TrimEdge::Start => {
            let max_extend_left_tl = ((clip_snapshot.source_in_ms as f64) / speed).floor() as u64;
            let earliest_from_source = old_start.saturating_sub(max_extend_left_tl);
            let min_start = left_neighbor_end.max(earliest_from_source);
            let max_start = old_end.saturating_sub(min_duration_ms);
            let clamped_start = snap_res.time_ms.clamp(min_start, max_start.max(min_start));

            let new_source_in = if clamped_start <= old_start {
                let delta_src = (((old_start - clamped_start) as f64) * speed).round() as u64;
                clip_snapshot.source_in_ms.saturating_sub(delta_src)
            } else {
                let delta_src = (((clamped_start - old_start) as f64) * speed).round() as u64;
                (clip_snapshot.source_in_ms + delta_src)
                    .min(clip_snapshot.source_out_ms.saturating_sub(1))
            };

            let clip = &mut project.tracks[track_idx].clips[clip_idx];
            clip.timeline_start_ms = clamped_start;
            clip.source_in_ms = new_source_in;
            let new_dur = clip.timeline_duration_ms();
            if let Some(tr) = clip.transition_in.as_mut() {
                tr.duration_ms = clamp_transition_duration_ms(new_dur, tr.duration_ms);
            }

            let snapped = snap_res.snapped_to.is_some() && clamped_start == snap_res.time_ms;
            EditFeedback {
                snapped,
                snap_time_ms: if snapped { Some(clamped_start) } else { None },
                actual_start_ms: clamped_start,
            }
        }
        TrimEdge::End => {
            let earliest_end = old_start.saturating_add(min_duration_ms);
            let max_tl_from_source =
                (((asset_duration_ms.saturating_sub(clip_snapshot.source_in_ms)) as f64) / speed)
                    .floor() as u64;
            let latest_from_source = old_start.saturating_add(max_tl_from_source);
            let max_end = right_neighbor_start.min(latest_from_source);
            let clamped_end = snap_res.time_ms.clamp(earliest_end, max_end.max(earliest_end));

            let target_tl_dur = clamped_end.saturating_sub(old_start);
            let delta_src = ((target_tl_dur as f64) * speed).round().max(1.0) as u64;
            let new_source_out = (clip_snapshot.source_in_ms + delta_src)
                .clamp(clip_snapshot.source_in_ms + 1, asset_duration_ms);

            let clip = &mut project.tracks[track_idx].clips[clip_idx];
            clip.source_out_ms = new_source_out;
            let new_dur = clip.timeline_duration_ms();
            if let Some(tr) = clip.transition_in.as_mut() {
                tr.duration_ms = clamp_transition_duration_ms(new_dur, tr.duration_ms);
            }
            let actual_end = clip.timeline_end_ms();

            let snapped =
                snap_res.snapped_to.is_some() && actual_end.abs_diff(snap_res.time_ms) <= 1;
            EditFeedback {
                snapped,
                snap_time_ms: if snapped { Some(actual_end) } else { None },
                actual_start_ms: clip.timeline_start_ms,
            }
        }
    };

    project.meta.updated_at_ms = now_epoch_ms();
    Ok(feedback)
}

/// Clamps incoming transition duration to `[50ms .. clip_duration / 2]` (never exceeding clip duration).
pub fn clamp_transition_duration_ms(clip_duration_ms: u64, requested_ms: u64) -> u64 {
    let safe_clip = clip_duration_ms.max(1);
    let max_allowed = (safe_clip / 2)
        .max(MIN_TRANSITION_DURATION_MS)
        .min(safe_clip);
    let min_allowed = MIN_TRANSITION_DURATION_MS.min(max_allowed);
    requested_ms.clamp(min_allowed, max_allowed)
}

fn sanitize_param_map(params: BTreeMap<String, f32>) -> Result<BTreeMap<String, f32>, CoreError> {
    let mut sanitized = BTreeMap::new();
    for (key, value) in params {
        if key.trim().is_empty() {
            return Err(CoreError::InvalidEffectParam {
                key,
                reason: "parameter key must not be empty".to_string(),
            });
        }
        if !value.is_finite() {
            return Err(CoreError::InvalidEffectParam {
                key,
                reason: "parameter value must be finite".to_string(),
            });
        }
        sanitized.insert(
            key,
            value.clamp(-MAX_ABS_EFFECT_PARAM, MAX_ABS_EFFECT_PARAM),
        );
    }
    Ok(sanitized)
}

/// Attaches a new effect instance to `clip_id` and returns its generated instance UUID.
pub fn add_clip_effect(
    project: &mut Project,
    clip_id: &str,
    effect_id: &str,
    default_params: BTreeMap<String, f32>,
) -> Result<String, CoreError> {
    if effect_id.trim().is_empty() {
        return Err(CoreError::InvalidEffectParam {
            key: "effect_id".to_string(),
            reason: "effect_id must not be empty".to_string(),
        });
    }
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    let params = sanitize_param_map(default_params)?;
    let instance_id = Uuid::new_v4().to_string();
    project.tracks[track_idx].clips[clip_idx]
        .effects
        .push(EffectInstance {
            id: instance_id.clone(),
            effect_id: effect_id.trim().to_string(),
            enabled: true,
            params,
        });
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(instance_id)
}

/// Removes an effect instance from `clip_id`.
pub fn remove_clip_effect(
    project: &mut Project,
    clip_id: &str,
    instance_id: &str,
) -> Result<(), CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    let effects = &mut project.tracks[track_idx].clips[clip_idx].effects;
    let pos = effects
        .iter()
        .position(|e| e.id == instance_id)
        .ok_or_else(|| CoreError::EffectInstanceNotFound(instance_id.to_string()))?;
    effects.remove(pos);
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Toggles an effect instance on `clip_id` and returns its new `enabled` state.
pub fn toggle_clip_effect(
    project: &mut Project,
    clip_id: &str,
    instance_id: &str,
) -> Result<bool, CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    let effects = &mut project.tracks[track_idx].clips[clip_idx].effects;
    let inst = effects
        .iter_mut()
        .find(|e| e.id == instance_id)
        .ok_or_else(|| CoreError::EffectInstanceNotFound(instance_id.to_string()))?;
    inst.enabled = !inst.enabled;
    let enabled = inst.enabled;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(enabled)
}

/// Updates a parameter value on an effect instance, clamping out-of-range finite values.
pub fn set_clip_effect_param(
    project: &mut Project,
    clip_id: &str,
    instance_id: &str,
    key: &str,
    value: f32,
) -> Result<(), CoreError> {
    if key.trim().is_empty() {
        return Err(CoreError::InvalidEffectParam {
            key: key.to_string(),
            reason: "parameter key must not be empty".to_string(),
        });
    }
    if !value.is_finite() {
        return Err(CoreError::InvalidEffectParam {
            key: key.to_string(),
            reason: "parameter value must be finite".to_string(),
        });
    }
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    let effects = &mut project.tracks[track_idx].clips[clip_idx].effects;
    let inst = effects
        .iter_mut()
        .find(|e| e.id == instance_id)
        .ok_or_else(|| CoreError::EffectInstanceNotFound(instance_id.to_string()))?;
    inst.params.insert(
        key.trim().to_string(),
        value.clamp(-MAX_ABS_EFFECT_PARAM, MAX_ABS_EFFECT_PARAM),
    );
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Sets or updates the incoming transition on `clip_id`, clamping duration to `[50ms .. clip_duration / 2]`.
pub fn set_clip_transition_in(
    project: &mut Project,
    clip_id: &str,
    transition_id: &str,
    duration_ms: u64,
    params: BTreeMap<String, f32>,
) -> Result<(), CoreError> {
    if transition_id.trim().is_empty() {
        return Err(CoreError::InvalidEffectParam {
            key: "transition_id".to_string(),
            reason: "transition_id must not be empty".to_string(),
        });
    }
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    let sanitized_params = sanitize_param_map(params)?;
    let clip = &mut project.tracks[track_idx].clips[clip_idx];
    let clamped_duration = clamp_transition_duration_ms(clip.timeline_duration_ms(), duration_ms);
    clip.transition_in = Some(TransitionRef {
        transition_id: transition_id.trim().to_string(),
        duration_ms: clamped_duration,
        params: sanitized_params,
    });
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Sets spatial transform and opacity on `clip_id`, clamping finite values into valid ranges.
pub fn set_clip_transform(
    project: &mut Project,
    clip_id: &str,
    transform: ClipTransform,
) -> Result<ClipTransform, CoreError> {
    let clamped = transform.try_clamp().ok_or_else(|| CoreError::InvalidEffectParam {
        key: "transform".to_string(),
        reason: "transform fields must be finite numbers".to_string(),
    })?;
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    project.tracks[track_idx].clips[clip_idx].transform = clamped;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(clamped)
}

/// Resets spatial transform and opacity on `clip_id` back to identity defaults.
pub fn reset_clip_transform(project: &mut Project, clip_id: &str) -> Result<(), CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    project.tracks[track_idx].clips[clip_idx].transform = ClipTransform::default();
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Inserts or updates a keyframe on `clip_id` for `property` at `local_ms` (+/- 20ms merge window).
pub fn upsert_keyframe(
    project: &mut Project,
    clip_id: &str,
    property: &str,
    local_ms: u64,
    value: f32,
    easing: EasingCurve,
) -> Result<(), CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    let clip = &mut project.tracks[track_idx].clips[clip_idx];
    let clamped_ms = local_ms.min(clip.timeline_duration_ms());
    upsert_track_point(&mut clip.keyframes, property, clamped_ms, value, easing)?;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Deletes a keyframe near `local_ms` on `clip_id` for `property`.
pub fn delete_keyframe(
    project: &mut Project,
    clip_id: &str,
    property: &str,
    local_ms: u64,
) -> Result<bool, CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    let clip = &mut project.tracks[track_idx].clips[clip_idx];
    let removed = delete_track_point(&mut clip.keyframes, property, local_ms);
    if removed {
        project.meta.updated_at_ms = now_epoch_ms();
    }
    Ok(removed)
}

/// Updates the outgoing interpolation easing curve for a keyframe index on `property`.
pub fn set_keyframe_easing(
    project: &mut Project,
    clip_id: &str,
    property: &str,
    keyframe_index: usize,
    easing: EasingCurve,
) -> Result<(), CoreError> {
    let clean_easing = easing.try_sanitize().ok_or_else(|| CoreError::InvalidEffectParam {
        key: "easing".to_string(),
        reason: "easing control points must be finite".to_string(),
    })?;
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    let prop = property.trim();
    let clip = &mut project.tracks[track_idx].clips[clip_idx];
    let track = clip
        .keyframes
        .iter_mut()
        .find(|t| t.property == prop)
        .ok_or_else(|| CoreError::InvalidEffectParam {
            key: prop.to_string(),
            reason: "keyframe track not found".to_string(),
        })?;
    let pt = track
        .points
        .get_mut(keyframe_index)
        .ok_or_else(|| CoreError::InvalidEffectParam {
            key: prop.to_string(),
            reason: format!("keyframe index {keyframe_index} out of bounds"),
        })?;
    pt.easing = clean_easing;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Evaluates animated transform and effect parameter state on `clip_id` at `local_ms`.
pub fn evaluate_clip_at(
    project: &Project,
    clip_id: &str,
    local_ms: u64,
) -> Result<EvaluatedClipState, CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    let clip = &project.tracks[track_idx].clips[clip_idx];
    Ok(evaluate_clip_state(clip, local_ms.min(clip.timeline_duration_ms())))
}

/// Removes any incoming transition from `clip_id`.
pub fn clear_clip_transition_in(project: &mut Project, clip_id: &str) -> Result<(), CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    project.tracks[track_idx].clips[clip_idx].transition_in = None;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Splits a clip into two adjacent clips at `split_at_ms` and returns `(left_id, right_id)`.
pub fn split_clip(
    project: &mut Project,
    clip_id: &str,
    split_at_ms: u64,
) -> Result<(String, String), CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }

    let min_dur = frame_duration_ms(project.meta.fps);
    let clip = project.tracks[track_idx].clips[clip_idx].clone();
    let clip_start = clip.timeline_start_ms;
    let clip_end = clip.timeline_end_ms();

    if split_at_ms < clip_start.saturating_add(min_dur)
        || split_at_ms > clip_end.saturating_sub(min_dur)
    {
        return Err(CoreError::InvalidSplitPoint { split_at_ms });
    }

    let source_span = clip.source_out_ms.saturating_sub(clip.source_in_ms);
    let offset_tl_ms = split_at_ms - clip_start;
    let mapped_offset = map_timeline_to_source_offset_ms(
        offset_tl_ms,
        source_span,
        clip.speed,
        clip.speed_ramp.as_deref(),
        false,
    );
    let split_source_ms = if clip.reversed {
        clip.source_out_ms.saturating_sub(mapped_offset)
    } else {
        clip.source_in_ms.saturating_add(mapped_offset)
    };

    if split_source_ms <= clip.source_in_ms || split_source_ms >= clip.source_out_ms {
        return Err(CoreError::InvalidSplitPoint { split_at_ms });
    }

    let split_frac = (mapped_offset as f32 / source_span.max(1) as f32).clamp(0.01, 0.99);
    let (left_ramp, right_ramp) = split_speed_ramp_at(clip.speed_ramp.as_deref(), split_frac);

    let left_id = clip.id.clone();
    let right_id = Uuid::new_v4().to_string();

    let mut left_keyframes = Vec::new();
    let mut right_keyframes = Vec::new();
    for track in &clip.keyframes {
        let left_pts: Vec<_> = track
            .points
            .iter()
            .filter(|p| p.time_ms <= offset_tl_ms)
            .copied()
            .collect();
        if !left_pts.is_empty() {
            left_keyframes.push(KeyframeTrack {
                property: track.property.clone(),
                points: left_pts,
            });
        }
        let right_pts: Vec<_> = track
            .points
            .iter()
            .filter(|p| p.time_ms >= offset_tl_ms)
            .map(|p| crate::keyframes::Keyframe {
                time_ms: p.time_ms - offset_tl_ms,
                value: p.value,
                easing: p.easing,
            })
            .collect();
        if !right_pts.is_empty() {
            right_keyframes.push(KeyframeTrack {
                property: track.property.clone(),
                points: right_pts,
            });
        }
    }

    let (left_in, left_out, right_in, right_out) = if clip.reversed {
        (split_source_ms, clip.source_out_ms, clip.source_in_ms, split_source_ms)
    } else {
        (clip.source_in_ms, split_source_ms, split_source_ms, clip.source_out_ms)
    };

    let mut left_clip = TimelineClip {
        source_in_ms: left_in,
        source_out_ms: left_out,
        speed_ramp: left_ramp,
        keyframes: left_keyframes,
        ..clip.clone()
    };
    let left_dur = left_clip.timeline_duration_ms();
    if let Some(tr) = left_clip.transition_in.as_mut() {
        tr.duration_ms = clamp_transition_duration_ms(left_dur, tr.duration_ms);
    }
    let right_start = left_clip.timeline_end_ms().max(split_at_ms);
    let right_clip = TimelineClip {
        id: right_id.clone(),
        asset_id: clip.asset_id,
        timeline_start_ms: right_start,
        source_in_ms: right_in,
        source_out_ms: right_out,
        speed: clip.speed,
        speed_ramp: right_ramp,
        reversed: clip.reversed,
        transition_in: None,
        effects: clip.effects,
        transform: clip.transform,
        keyframes: right_keyframes,
    };

    let track = &mut project.tracks[track_idx];
    track.clips[clip_idx] = left_clip;
    track.clips.insert(clip_idx + 1, right_clip);
    ripple_track_after_clip(track, clip_idx + 1);
    project.meta.updated_at_ms = now_epoch_ms();

    Ok((left_id, right_id))
}

/// Deletes a clip from its track.
pub fn delete_clip(project: &mut Project, clip_id: &str) -> Result<(), CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }

    project.tracks[track_idx].clips.remove(clip_idx);
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Duplicates `clip_id` immediately after the original without overlapping subsequent clips.
pub fn duplicate_clip(project: &mut Project, clip_id: &str) -> Result<String, CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }

    let track = &mut project.tracks[track_idx];
    track.clips.sort_by_key(|c| c.timeline_start_ms);

    let orig_idx = track
        .clips
        .iter()
        .position(|c| c.id == clip_id)
        .unwrap_or(clip_idx);
    let original = track.clips[orig_idx].clone();
    let duration_ms = original.timeline_duration_ms();
    let desired_start = original.timeline_end_ms();
    let actual_start = resolve_forward_collision(&track.clips, desired_start, duration_ms);

    let new_id = Uuid::new_v4().to_string();
    let duplicate = TimelineClip {
        id: new_id.clone(),
        asset_id: original.asset_id,
        timeline_start_ms: actual_start,
        source_in_ms: original.source_in_ms,
        source_out_ms: original.source_out_ms,
        speed: original.speed,
        speed_ramp: original.speed_ramp,
        reversed: original.reversed,
        transition_in: None,
        effects: original.effects,
        transform: original.transform,
        keyframes: original.keyframes,
    };

    track.clips.push(duplicate);
    track.clips.sort_by_key(|c| c.timeline_start_ms);
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(new_id)
}

/// Updates clip playback speed (`0.25..=4.0`) and ripples subsequent clips forward if needed to avoid overlap.
pub fn set_clip_speed(project: &mut Project, clip_id: &str, speed: f32) -> Result<(), CoreError> {
    if !speed.is_finite() || !(MIN_EDIT_CLIP_SPEED..=MAX_EDIT_CLIP_SPEED).contains(&speed) {
        return Err(CoreError::InvalidClipSpeed(speed));
    }

    let (track_idx, _) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }

    let track = &mut project.tracks[track_idx];
    track.clips.sort_by_key(|c| c.timeline_start_ms);

    let clip_idx = track
        .clips
        .iter()
        .position(|c| c.id == clip_id)
        .ok_or_else(|| CoreError::ClipNotFound(clip_id.to_string()))?;

    track.clips[clip_idx].speed = speed;
    track.clips[clip_idx].speed_ramp = None;
    let new_dur = track.clips[clip_idx].timeline_duration_ms();
    if let Some(tr) = track.clips[clip_idx].transition_in.as_mut() {
        tr.duration_ms = clamp_transition_duration_ms(new_dur, tr.duration_ms);
    }
    let mut prev_end = track.clips[clip_idx].timeline_end_ms();

    // Push subsequent clips on the same track right only as far as needed to prevent overlap.
    for next in track.clips.iter_mut().skip(clip_idx + 1) {
        if next.timeline_start_ms < prev_end {
            next.timeline_start_ms = prev_end;
        }
        prev_end = next.timeline_end_ms();
    }

    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

fn ripple_track_after_clip(track: &mut Track, clip_idx: usize) {
    let mut prev_end = track.clips[clip_idx].timeline_end_ms();
    for next in track.clips.iter_mut().skip(clip_idx + 1) {
        if next.timeline_start_ms < prev_end {
            next.timeline_start_ms = prev_end;
        }
        prev_end = next.timeline_end_ms();
    }
}

/// Sets or clears a piecewise speed ramp (`0.15..=8.0`) on a clip and ripples subsequent clips forward if needed.
pub fn set_clip_speed_ramp(
    project: &mut Project,
    clip_id: &str,
    points: Option<Vec<SpeedPoint>>,
) -> Result<(), CoreError> {
    let validated = match points {
        None => None,
        Some(raw) => {
            if raw.len() < 2 {
                return Err(CoreError::InvalidSpeedRamp(
                    "Speed ramp requires at least 2 control points".to_string(),
                ));
            }
            for pt in &raw {
                if !pt.source_progress.is_finite() || !(0.0..=1.0).contains(&pt.source_progress) {
                    return Err(CoreError::InvalidSpeedRamp(format!(
                        "Point source_progress {} must be within 0.0..=1.0",
                        pt.source_progress
                    )));
                }
                if !pt.speed.is_finite() || !(MIN_SPEED_RAMP..=MAX_SPEED_RAMP).contains(&pt.speed) {
                    return Err(CoreError::InvalidSpeedRamp(format!(
                        "Point speed {} must be within 0.15..=8.0",
                        pt.speed
                    )));
                }
            }
            let normalized = normalize_speed_points(&raw).ok_or_else(|| {
                CoreError::InvalidSpeedRamp("Speed ramp must span at least 2 distinct positions".to_string())
            })?;
            Some(normalized)
        }
    };

    let (track_idx, _) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }

    let track = &mut project.tracks[track_idx];
    track.clips.sort_by_key(|c| c.timeline_start_ms);
    let clip_idx = track
        .clips
        .iter()
        .position(|c| c.id == clip_id)
        .ok_or_else(|| CoreError::ClipNotFound(clip_id.to_string()))?;

    track.clips[clip_idx].speed_ramp = validated;
    let new_dur = track.clips[clip_idx].timeline_duration_ms();
    if let Some(tr) = track.clips[clip_idx].transition_in.as_mut() {
        tr.duration_ms = clamp_transition_duration_ms(new_dur, tr.duration_ms);
    }
    ripple_track_after_clip(track, clip_idx);
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Applies a built-in velocity [`SpeedPreset`] to a clip (`Normal` resets constant speed to `1.0x`).
pub fn apply_speed_preset(
    project: &mut Project,
    clip_id: &str,
    preset: SpeedPreset,
) -> Result<(), CoreError> {
    if preset == SpeedPreset::Normal {
        return set_clip_speed(project, clip_id, 1.0);
    }
    set_clip_speed_ramp(project, clip_id, preset.to_points())
}

/// Toggles reverse playback on a clip.
pub fn set_clip_reversed(
    project: &mut Project,
    clip_id: &str,
    reversed: bool,
) -> Result<(), CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    project.tracks[track_idx].clips[clip_idx].reversed = reversed;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Inserts a still-image freeze frame clip into `clip_id` at `timeline_at_ms`, splitting if strictly inside
/// and rippling subsequent clips forward by `duration_ms` without collisions. Returns the freeze clip ID.
pub fn insert_freeze_frame(
    project: &mut Project,
    clip_id: &str,
    timeline_at_ms: u64,
    still_image_path: impl Into<String>,
    duration_ms: u64,
) -> Result<String, CoreError> {
    let image_path = still_image_path.into();
    if image_path.trim().is_empty() {
        return Err(CoreError::InvalidFreezeFrame(
            "Still image path must not be empty".to_string(),
        ));
    }
    if !(MIN_FREEZE_DURATION_MS..=MAX_FREEZE_DURATION_MS).contains(&duration_ms) {
        return Err(CoreError::InvalidFreezeFrame(format!(
            "Freeze duration {duration_ms}ms must be within {MIN_FREEZE_DURATION_MS}..={MAX_FREEZE_DURATION_MS}"
        )));
    }

    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    if project.tracks[track_idx].locked {
        return Err(CoreError::TrackLocked(project.tracks[track_idx].id.clone()));
    }
    if project.tracks[track_idx].kind != TrackKind::Video {
        return Err(CoreError::InvalidFreezeFrame(
            "Freeze frame requires a video clip".to_string(),
        ));
    }

    let orig_clip = project.tracks[track_idx].clips[clip_idx].clone();
    let clip_start = orig_clip.timeline_start_ms;
    let clip_end = orig_clip.timeline_end_ms();
    if timeline_at_ms < clip_start || timeline_at_ms > clip_end {
        return Err(CoreError::InvalidFreezeFrame(format!(
            "Freeze position {timeline_at_ms}ms must fall within [{clip_start}..={clip_end}]"
        )));
    }

    let orig_asset = project
        .assets
        .iter()
        .find(|a| a.id == orig_clip.asset_id)
        .cloned()
        .ok_or_else(|| CoreError::AssetNotFound(orig_clip.asset_id.clone()))?;

    let freeze_asset_id = Uuid::new_v4().to_string();
    project.assets.push(MediaAsset {
        id: freeze_asset_id.clone(),
        kind: MediaKind::Video,
        display_name: format!("{} (стоп-кадр)", orig_asset.display_name),
        source_path: image_path,
        proxy_path: None,
        duration_ms,
        width: orig_asset.width,
        height: orig_asset.height,
        fps: orig_asset.fps,
        waveform_peaks: Vec::new(),
        is_still_image: true,
    });

    let min_dur = frame_duration_ms(project.meta.fps);
    let can_split = timeline_at_ms >= clip_start.saturating_add(min_dur)
        && timeline_at_ms <= clip_end.saturating_sub(min_dur);

    let insert_start_ms = if can_split {
        let (_left_id, right_id) = split_clip(project, clip_id, timeline_at_ms)?;
        let track = &mut project.tracks[track_idx];
        let left_end = track
            .clips
            .iter()
            .find(|c| c.id == clip_id)
            .map(TimelineClip::timeline_end_ms)
            .unwrap_or(timeline_at_ms);
        for c in track.clips.iter_mut() {
            if c.id == right_id || (c.timeline_start_ms >= left_end && c.id != clip_id) {
                c.timeline_start_ms = c.timeline_start_ms.saturating_add(duration_ms);
            }
        }
        left_end
    } else if timeline_at_ms.saturating_sub(clip_start) <= clip_end.saturating_sub(timeline_at_ms) {
        let track = &mut project.tracks[track_idx];
        for c in track.clips.iter_mut() {
            if c.timeline_start_ms >= clip_start {
                c.timeline_start_ms = c.timeline_start_ms.saturating_add(duration_ms);
            }
        }
        clip_start
    } else {
        let track = &mut project.tracks[track_idx];
        for c in track.clips.iter_mut() {
            if c.timeline_start_ms >= clip_end {
                c.timeline_start_ms = c.timeline_start_ms.saturating_add(duration_ms);
            }
        }
        clip_end
    };

    let freeze_clip_id = Uuid::new_v4().to_string();
    let freeze_clip = TimelineClip {
        id: freeze_clip_id.clone(),
        asset_id: freeze_asset_id,
        timeline_start_ms: insert_start_ms,
        source_in_ms: 0,
        source_out_ms: duration_ms,
        speed: 1.0,
        speed_ramp: None,
        reversed: false,
        transition_in: None,
        effects: orig_clip.effects,
        transform: orig_clip.transform,
        keyframes: Vec::new(),
    };

    let track = &mut project.tracks[track_idx];
    track.clips.push(freeze_clip);
    track.clips.sort_by_key(|c| c.timeline_start_ms);
    if let Some(freeze_idx) = track.clips.iter().position(|c| c.id == freeze_clip_id) {
        ripple_track_after_clip(track, freeze_idx);
    }
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(freeze_clip_id)
}

/// Maps local timeline timestamp inside `clip_id` into absolute source asset timestamp (ms).
pub fn map_clip_timeline_to_source_ms(
    project: &Project,
    clip_id: &str,
    local_timeline_ms: u64,
) -> Result<u64, CoreError> {
    let (track_idx, clip_idx) = find_clip_location(project, clip_id)?;
    let clip = &project.tracks[track_idx].clips[clip_idx];
    let source_span = clip.source_out_ms.saturating_sub(clip.source_in_ms);
    let offset = map_timeline_to_source_offset_ms(
        local_timeline_ms,
        source_span,
        clip.speed,
        clip.speed_ramp.as_deref(),
        clip.reversed,
    );
    Ok(clip.source_in_ms.saturating_add(offset))
}

/// Sets the timeline pre-render / loop work area after validating `end_ms > start_ms`.
pub fn set_work_area(project: &mut Project, start_ms: u64, end_ms: u64) -> Result<(), CoreError> {
    if end_ms <= start_ms {
        return Err(CoreError::InvalidWorkArea { start_ms, end_ms });
    }
    project.work_area = Some(WorkArea { start_ms, end_ms });
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Clears the timeline work area selection.
pub fn clear_work_area(project: &mut Project) {
    project.work_area = None;
    project.meta.updated_at_ms = now_epoch_ms();
}

/// Creates and stores a named sub-clip segment carved from an imported asset.
pub fn add_segment(
    project: &mut Project,
    asset_id: &str,
    name: &str,
    source_in_ms: u64,
    source_out_ms: u64,
) -> Result<String, CoreError> {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return Err(CoreError::InvalidSegmentName);
    }

    let asset = project
        .assets
        .iter()
        .find(|a| a.id == asset_id)
        .ok_or_else(|| CoreError::AssetNotFound(asset_id.to_string()))?;

    if source_out_ms <= source_in_ms || source_out_ms > asset.duration_ms {
        return Err(CoreError::InvalidSourceRange {
            source_in_ms,
            source_out_ms,
            asset_duration_ms: asset.duration_ms,
        });
    }

    let id = Uuid::new_v4().to_string();
    project.segments.push(ClipSegment {
        id: id.clone(),
        asset_id: asset_id.to_string(),
        name: trimmed.to_string(),
        source_in_ms,
        source_out_ms,
    });
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(id)
}

/// Removes a saved clip segment by ID.
pub fn delete_segment(project: &mut Project, segment_id: &str) -> Result<(), CoreError> {
    let idx = project
        .segments
        .iter()
        .position(|s| s.id == segment_id)
        .ok_or_else(|| CoreError::SegmentNotFound(segment_id.to_string()))?;
    project.segments.remove(idx);
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Places a saved [`ClipSegment`] onto `track_id` near `start_ms` in the nearest non-overlapping slot.
pub fn add_segment_to_timeline(
    project: &mut Project,
    segment_id: &str,
    track_id: &str,
    start_ms: u64,
) -> Result<String, CoreError> {
    let seg = project
        .segments
        .iter()
        .find(|s| s.id == segment_id)
        .cloned()
        .ok_or_else(|| CoreError::SegmentNotFound(segment_id.to_string()))?;

    let track = project
        .tracks
        .iter()
        .find(|t| t.id == track_id)
        .ok_or_else(|| CoreError::TrackNotFound(track_id.to_string()))?;

    let seg_dur = seg.source_out_ms.saturating_sub(seg.source_in_ms).max(1);
    let placement_ms = find_nearest_non_overlapping_start(&track.clips, start_ms, seg_dur);

    add_clip_to_track(
        project,
        track_id,
        &seg.asset_id,
        Some(placement_ms),
        seg.source_in_ms,
        seg.source_out_ms,
        1.0,
    )
}

/// Updates the generated proxy file path on a media asset.
pub fn set_asset_proxy_path(
    project: &mut Project,
    asset_id: &str,
    proxy_path: Option<String>,
) -> Result<(), CoreError> {
    let asset = project
        .assets
        .iter_mut()
        .find(|a| a.id == asset_id)
        .ok_or_else(|| CoreError::AssetNotFound(asset_id.to_string()))?;
    asset.proxy_path = proxy_path;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Validates and updates the project's proxy configuration.
pub fn update_proxy_config(project: &mut Project, proxy: ProxyConfig) -> Result<(), CoreError> {
    validate_proxy_config(&proxy)?;
    project.meta.proxy = proxy;
    project.meta.updated_at_ms = now_epoch_ms();
    Ok(())
}

/// Computes total timeline duration across all tracks in milliseconds.
pub fn total_timeline_duration_ms(project: &Project) -> u64 {
    project
        .tracks
        .iter()
        .flat_map(|track| track.clips.iter())
        .map(TimelineClip::timeline_end_ms)
        .max()
        .unwrap_or(0)
}

fn is_kind_compatible(asset_kind: MediaKind, track_kind: TrackKind) -> bool {
    matches!(
        (asset_kind, track_kind),
        (MediaKind::Video, TrackKind::Video) | (MediaKind::Audio, TrackKind::Audio)
    )
}

fn find_clip_location(project: &Project, clip_id: &str) -> Result<(usize, usize), CoreError> {
    for (track_idx, track) in project.tracks.iter().enumerate() {
        if let Some(clip_idx) = track.clips.iter().position(|c| c.id == clip_id) {
            return Ok((track_idx, clip_idx));
        }
    }
    Err(CoreError::ClipNotFound(clip_id.to_string()))
}

fn collect_snap_targets(
    project: &Project,
    excluded_clip_id: Option<&str>,
    excluded_edge: Option<(&str, TrimEdge)>,
    playhead_ms: Option<u64>,
) -> Vec<SnapTarget> {
    let mut targets = vec![SnapTarget::TimelineStart];

    if let Some(ph) = playhead_ms {
        targets.push(SnapTarget::Playhead(ph));
    }

    for beat in project.beats.active_beats() {
        targets.push(SnapTarget::Beat(beat.time_ms));
    }

    for track in &project.tracks {
        for clip in &track.clips {
            if excluded_clip_id == Some(clip.id.as_str()) {
                continue;
            }
            let skip_start = excluded_edge == Some((clip.id.as_str(), TrimEdge::Start));
            let skip_end = excluded_edge == Some((clip.id.as_str(), TrimEdge::End));
            if !skip_start {
                targets.push(SnapTarget::ClipEdge(clip.timeline_start_ms));
            }
            if !skip_end {
                targets.push(SnapTarget::ClipEdge(clip.timeline_end_ms()));
            }
        }
    }

    targets
}

fn resolve_forward_collision(
    sorted_clips: &[TimelineClip],
    requested_start_ms: u64,
    duration_ms: u64,
) -> u64 {
    let mut candidate = requested_start_ms;
    for existing in sorted_clips {
        let ex_start = existing.timeline_start_ms;
        let ex_end = existing.timeline_end_ms();
        let cand_end = candidate.saturating_add(duration_ms);
        if candidate < ex_end && cand_end > ex_start {
            candidate = ex_end;
        }
    }
    candidate
}

fn find_nearest_non_overlapping_start(
    other_clips: &[TimelineClip],
    desired_start_ms: u64,
    duration_ms: u64,
) -> u64 {
    if other_clips.is_empty() {
        return desired_start_ms;
    }

    let mut sorted = other_clips.to_vec();
    sorted.sort_by_key(|c| c.timeline_start_ms);

    let mut best_start: Option<u64> = None;
    let mut best_dist = u64::MAX;
    let mut cursor = 0_u64;

    for clip in &sorted {
        let gap_end = clip.timeline_start_ms;
        if gap_end >= cursor.saturating_add(duration_ms) {
            let max_valid = gap_end - duration_ms;
            let clamped = desired_start_ms.clamp(cursor, max_valid);
            let dist = desired_start_ms.abs_diff(clamped);
            if dist < best_dist {
                best_dist = dist;
                best_start = Some(clamped);
            }
        }
        cursor = cursor.max(clip.timeline_end_ms());
    }

    // Trailing open interval `[cursor, infinity)`.
    let trailing = desired_start_ms.max(cursor);
    let trailing_dist = desired_start_ms.abs_diff(trailing);
    if trailing_dist < best_dist || best_start.is_none() {
        trailing
    } else {
        best_start.unwrap_or(trailing)
    }
}
