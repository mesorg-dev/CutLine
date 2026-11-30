use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

use crate::error::CoreError;
use crate::models::{
    ClipTransform, TimelineClip, MAX_TRANSFORM_OFFSET, MAX_TRANSFORM_OPACITY,
    MAX_TRANSFORM_ROTATION_DEG, MAX_TRANSFORM_SCALE, MIN_TRANSFORM_OFFSET, MIN_TRANSFORM_OPACITY,
    MIN_TRANSFORM_ROTATION_DEG, MIN_TRANSFORM_SCALE,
};

pub const KEYFRAME_MERGE_TOLERANCE_MS: u64 = 20;

pub const KF_OFFSET_X: &str = "transform.offset_x";
pub const KF_OFFSET_Y: &str = "transform.offset_y";
pub const KF_SCALE: &str = "transform.scale";
pub const KF_ROTATION: &str = "transform.rotation";
pub const KF_OPACITY: &str = "transform.opacity";

/// Builds the canonical keyframe track property key for a clip effect parameter.
pub fn effect_param_key(instance_id: &str, param_key: &str) -> String {
    format!("effect:{instance_id}:{param_key}")
}

/// Interpolation easing curve attached to an outgoing keyframe segment.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize, Default)]
pub enum EasingCurve {
    #[default]
    Linear,
    EaseIn,
    EaseOut,
    EaseInOut,
    EaseOutExpo,
    EaseInExpo,
    Overshoot,
    CubicBezier {
        x1: f32,
        y1: f32,
        x2: f32,
        y2: f32,
    },
}

impl EasingCurve {
    /// Validates finiteness and clamps cubic bezier control handles into usable ranges.
    pub fn try_sanitize(self) -> Option<Self> {
        match self {
            Self::CubicBezier { x1, y1, x2, y2 } => {
                if !x1.is_finite() || !y1.is_finite() || !x2.is_finite() || !y2.is_finite() {
                    return None;
                }
                Some(Self::CubicBezier {
                    x1: x1.clamp(0.0, 1.0),
                    y1: y1.clamp(-2.0, 3.0),
                    x2: x2.clamp(0.0, 1.0),
                    y2: y2.clamp(-2.0, 3.0),
                })
            }
            other => Some(other),
        }
    }
}

/// Single keyframe point anchored at local millisecond offset from the start of a clip.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Keyframe {
    pub time_ms: u64,
    pub value: f32,
    #[serde(default)]
    pub easing: EasingCurve,
}

/// Time-sorted keyframe track bound to one animatable clip property.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct KeyframeTrack {
    pub property: String,
    #[serde(default)]
    pub points: Vec<Keyframe>,
}

/// Evaluated clip spatial transform and animated effect parameter values at a given local millisecond.
#[derive(Debug, Clone, PartialEq)]
pub struct EvaluatedClipState {
    pub transform: ClipTransform,
    pub effect_params: BTreeMap<String, f32>,
}

/// Solves `y(x)` for a cubic Bezier curve defined by `(0,0) -> (x1,y1) -> (x2,y2) -> (1,1)`
/// using Newton-Raphson iterations with a guaranteed bisection bracket fallback.
pub fn solve_cubic_bezier(x1: f32, y1: f32, x2: f32, y2: f32, x: f32) -> f32 {
    if !x.is_finite() || x <= 0.0 {
        return 0.0;
    }
    if x >= 1.0 {
        return 1.0;
    }

    let x1 = x1.clamp(0.0, 1.0) as f64;
    let x2 = x2.clamp(0.0, 1.0) as f64;
    let y1 = y1.clamp(-2.0, 3.0) as f64;
    let y2 = y2.clamp(-2.0, 3.0) as f64;
    let target_x = x as f64;

    let cx = 3.0 * x1;
    let bx = 3.0 * (x2 - x1) - cx;
    let ax = 1.0 - cx - bx;

    let cy = 3.0 * y1;
    let by = 3.0 * (y2 - y1) - cy;
    let ay = 1.0 - cy - by;

    let sample_x = |t: f64| ((ax * t + bx) * t + cx) * t;
    let sample_y = |t: f64| ((ay * t + by) * t + cy) * t;
    let sample_dx = |t: f64| (3.0 * ax * t + 2.0 * bx) * t + cx;

    let mut t = target_x;
    for _ in 0..8 {
        let err = sample_x(t) - target_x;
        if err.abs() < 1e-7 {
            return sample_y(t) as f32;
        }
        let dx = sample_dx(t);
        if dx.abs() < 1e-6 {
            break;
        }
        t = (t - err / dx).clamp(0.0, 1.0);
    }

    let mut lo = 0.0_f64;
    let mut hi = 1.0_f64;
    t = target_x;
    for _ in 0..24 {
        let sx = sample_x(t);
        if (sx - target_x).abs() < 1e-7 {
            break;
        }
        if target_x > sx {
            lo = t;
        } else {
            hi = t;
        }
        t = 0.5 * (lo + hi);
    }

    sample_y(t) as f32
}

/// Evaluates an [`EasingCurve`] for normalized progress `t` in `[0.0 .. 1.0]`.
pub fn evaluate_curve(curve: &EasingCurve, t: f32) -> f32 {
    if !t.is_finite() || t <= 0.0 {
        return 0.0;
    }
    if t >= 1.0 {
        return 1.0;
    }

    match *curve {
        EasingCurve::Linear => t,
        EasingCurve::EaseIn => solve_cubic_bezier(0.42, 0.0, 1.0, 1.0, t),
        EasingCurve::EaseOut => solve_cubic_bezier(0.0, 0.0, 0.58, 1.0, t),
        EasingCurve::EaseInOut => solve_cubic_bezier(0.42, 0.0, 0.58, 1.0, t),
        EasingCurve::EaseOutExpo => 1.0 - 2.0_f32.powf(-10.0 * t),
        EasingCurve::EaseInExpo => 2.0_f32.powf(10.0 * t - 10.0),
        EasingCurve::Overshoot => solve_cubic_bezier(0.34, 1.56, 0.64, 1.0, t),
        EasingCurve::CubicBezier { x1, y1, x2, y2 } => solve_cubic_bezier(x1, y1, x2, y2, t),
    }
}

/// Evaluates a single keyframe track at `local_ms`, returning `fallback` when no keys exist.
pub fn evaluate_track(track: &KeyframeTrack, local_ms: u64, fallback: f32) -> f32 {
    if track.points.is_empty() {
        return fallback;
    }
    if track.points.len() == 1 {
        return track.points[0].value;
    }

    // Defensive tolerance if unsorted tracks arrive from manually edited files
    let first = &track.points[0];
    if local_ms <= first.time_ms {
        return first.value;
    }
    let last = &track.points[track.points.len() - 1];
    if local_ms >= last.time_ms {
        return last.value;
    }

    for pair in track.points.windows(2) {
        let k0 = &pair[0];
        let k1 = &pair[1];
        if local_ms >= k0.time_ms && local_ms <= k1.time_ms {
            let span = k1.time_ms.saturating_sub(k0.time_ms);
            if span == 0 {
                return k1.value;
            }
            let raw_t = ((local_ms - k0.time_ms) as f32 / span as f32).clamp(0.0, 1.0);
            let eased = evaluate_curve(&k0.easing, raw_t);
            return k0.value + (k1.value - k0.value) * eased;
        }
    }

    last.value
}

/// Evaluates clip transform and effect parameters at `local_ms` relative to clip start.
pub fn evaluate_clip_state(clip: &TimelineClip, local_ms: u64) -> EvaluatedClipState {
    let find_val = |prop: &str, base: f32| -> f32 {
        clip.keyframes
            .iter()
            .find(|t| t.property == prop)
            .map(|t| evaluate_track(t, local_ms, base))
            .unwrap_or(base)
    };

    let raw_transform = ClipTransform {
        offset_x: find_val(KF_OFFSET_X, clip.transform.offset_x),
        offset_y: find_val(KF_OFFSET_Y, clip.transform.offset_y),
        scale: find_val(KF_SCALE, clip.transform.scale),
        rotation_deg: find_val(KF_ROTATION, clip.transform.rotation_deg),
        opacity: find_val(KF_OPACITY, clip.transform.opacity),
    };
    let transform = ClipTransform {
        offset_x: raw_transform
            .offset_x
            .clamp(MIN_TRANSFORM_OFFSET, MAX_TRANSFORM_OFFSET),
        offset_y: raw_transform
            .offset_y
            .clamp(MIN_TRANSFORM_OFFSET, MAX_TRANSFORM_OFFSET),
        scale: raw_transform
            .scale
            .clamp(MIN_TRANSFORM_SCALE, MAX_TRANSFORM_SCALE),
        rotation_deg: raw_transform
            .rotation_deg
            .clamp(MIN_TRANSFORM_ROTATION_DEG, MAX_TRANSFORM_ROTATION_DEG),
        opacity: raw_transform
            .opacity
            .clamp(MIN_TRANSFORM_OPACITY, MAX_TRANSFORM_OPACITY),
    };

    let mut effect_params = BTreeMap::new();
    for inst in &clip.effects {
        for (param_key, &base_val) in &inst.params {
            let full_key = effect_param_key(&inst.id, param_key);
            let evaluated = find_val(&full_key, base_val);
            effect_params.insert(full_key, evaluated);
        }
    }
    for track in &clip.keyframes {
        if track.property.starts_with("effect:") && !effect_params.contains_key(&track.property) {
            let val = evaluate_track(track, local_ms, 0.0);
            effect_params.insert(track.property.clone(), val);
        }
    }

    EvaluatedClipState {
        transform,
        effect_params,
    }
}

/// Normalizes a keyframe property upsert (merging within +/- 20ms and sorting by time_ms).
pub fn upsert_track_point(
    tracks: &mut Vec<KeyframeTrack>,
    property: &str,
    local_ms: u64,
    value: f32,
    easing: EasingCurve,
) -> Result<(), CoreError> {
    if property.trim().is_empty() {
        return Err(CoreError::InvalidEffectParam {
            key: "property".to_string(),
            reason: "keyframe property must not be empty".to_string(),
        });
    }
    if !value.is_finite() {
        return Err(CoreError::InvalidEffectParam {
            key: property.to_string(),
            reason: "keyframe value must be finite".to_string(),
        });
    }
    let clean_easing = easing.try_sanitize().ok_or_else(|| CoreError::InvalidEffectParam {
        key: "easing".to_string(),
        reason: "easing control points must be finite".to_string(),
    })?;

    let prop = property.trim();
    if let Some(track) = tracks.iter_mut().find(|t| t.property == prop) {
        if let Some((nearest_idx, _)) = track
            .points
            .iter()
            .enumerate()
            .filter(|(_, p)| p.time_ms.abs_diff(local_ms) <= KEYFRAME_MERGE_TOLERANCE_MS)
            .min_by_key(|(_, p)| p.time_ms.abs_diff(local_ms))
        {
            track.points[nearest_idx].value = value;
            track.points[nearest_idx].easing = clean_easing;
        } else {
            track.points.push(Keyframe {
                time_ms: local_ms,
                value,
                easing: clean_easing,
            });
            track.points.sort_by_key(|p| p.time_ms);
        }
    } else {
        tracks.push(KeyframeTrack {
            property: prop.to_string(),
            points: vec![Keyframe {
                time_ms: local_ms,
                value,
                easing: clean_easing,
            }],
        });
    }

    Ok(())
}

/// Deletes a keyframe near `local_ms` (+/- 20ms) on `property` and prunes empty tracks.
pub fn delete_track_point(tracks: &mut Vec<KeyframeTrack>, property: &str, local_ms: u64) -> bool {
    let prop = property.trim();
    let Some(track_idx) = tracks.iter().position(|t| t.property == prop) else {
        return false;
    };

    let track = &mut tracks[track_idx];
    let Some((nearest_idx, _)) = track
        .points
        .iter()
        .enumerate()
        .filter(|(_, p)| p.time_ms.abs_diff(local_ms) <= KEYFRAME_MERGE_TOLERANCE_MS)
        .min_by_key(|(_, p)| p.time_ms.abs_diff(local_ms))
    else {
        return false;
    };

    track.points.remove(nearest_idx);
    if track.points.is_empty() {
        tracks.remove(track_idx);
    }
    true
}
