use serde::{Deserialize, Serialize};

pub const MIN_SPEED_RAMP: f32 = 0.15;
pub const MAX_SPEED_RAMP: f32 = 8.0;
pub const DEFAULT_FREEZE_DURATION_MS: u64 = 2000;
pub const MIN_FREEZE_DURATION_MS: u64 = 200;
pub const MAX_FREEZE_DURATION_MS: u64 = 30_000;

/// Control point along a clip's piecewise-linear speed curve.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct SpeedPoint {
    /// Normalized position inside `[source_in_ms .. source_out_ms]` (`0.0..=1.0`).
    pub source_progress: f32,
    /// Instantaneous playback multiplier at this control point (`0.15..=8.0`).
    pub speed: f32,
}

/// Built-in velocity presets for speed ramping.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum SpeedPreset {
    Normal,
    Montage,
    Hero,
    Bullet,
    FlashIn,
    FlashOut,
}

impl SpeedPreset {
    /// Returns the speed-ramp points for the given preset, or `None` for constant `1.0x` normal playback.
    pub fn to_points(self) -> Option<Vec<SpeedPoint>> {
        match self {
            SpeedPreset::Normal => None,
            SpeedPreset::Montage => Some(vec![
                SpeedPoint {
                    source_progress: 0.0,
                    speed: 3.5,
                },
                SpeedPoint {
                    source_progress: 0.32,
                    speed: 3.0,
                },
                SpeedPoint {
                    source_progress: 0.45,
                    speed: 0.45,
                },
                SpeedPoint {
                    source_progress: 0.62,
                    speed: 0.45,
                },
                SpeedPoint {
                    source_progress: 0.78,
                    speed: 2.8,
                },
                SpeedPoint {
                    source_progress: 1.0,
                    speed: 2.8,
                },
            ]),
            SpeedPreset::Hero => Some(vec![
                SpeedPoint {
                    source_progress: 0.0,
                    speed: 2.4,
                },
                SpeedPoint {
                    source_progress: 0.28,
                    speed: 2.0,
                },
                SpeedPoint {
                    source_progress: 0.44,
                    speed: 0.35,
                },
                SpeedPoint {
                    source_progress: 0.66,
                    speed: 0.35,
                },
                SpeedPoint {
                    source_progress: 0.82,
                    speed: 1.8,
                },
                SpeedPoint {
                    source_progress: 1.0,
                    speed: 1.2,
                },
            ]),
            SpeedPreset::Bullet => Some(vec![
                SpeedPoint {
                    source_progress: 0.0,
                    speed: 1.6,
                },
                SpeedPoint {
                    source_progress: 0.22,
                    speed: 1.5,
                },
                SpeedPoint {
                    source_progress: 0.32,
                    speed: 0.25,
                },
                SpeedPoint {
                    source_progress: 0.68,
                    speed: 0.25,
                },
                SpeedPoint {
                    source_progress: 0.78,
                    speed: 1.6,
                },
                SpeedPoint {
                    source_progress: 1.0,
                    speed: 1.6,
                },
            ]),
            SpeedPreset::FlashIn => Some(vec![
                SpeedPoint {
                    source_progress: 0.0,
                    speed: 5.0,
                },
                SpeedPoint {
                    source_progress: 0.16,
                    speed: 3.2,
                },
                SpeedPoint {
                    source_progress: 0.34,
                    speed: 1.0,
                },
                SpeedPoint {
                    source_progress: 1.0,
                    speed: 1.0,
                },
            ]),
            SpeedPreset::FlashOut => Some(vec![
                SpeedPoint {
                    source_progress: 0.0,
                    speed: 1.0,
                },
                SpeedPoint {
                    source_progress: 0.66,
                    speed: 1.0,
                },
                SpeedPoint {
                    source_progress: 0.84,
                    speed: 3.2,
                },
                SpeedPoint {
                    source_progress: 1.0,
                    speed: 5.0,
                },
            ]),
        }
    }
}

/// Validates and normalizes speed curve control points sorted on `[0.0..=1.0]`.
pub fn normalize_speed_points(points: &[SpeedPoint]) -> Option<Vec<SpeedPoint>> {
    let mut cleaned: Vec<SpeedPoint> = points
        .iter()
        .filter(|p| p.source_progress.is_finite() && p.speed.is_finite())
        .map(|p| SpeedPoint {
            source_progress: p.source_progress.clamp(0.0, 1.0),
            speed: p.speed.clamp(MIN_SPEED_RAMP, MAX_SPEED_RAMP),
        })
        .collect();
    if cleaned.len() < 2 {
        return None;
    }
    cleaned.sort_by(|a, b| a.source_progress.total_cmp(&b.source_progress));

    let mut deduped: Vec<SpeedPoint> = Vec::with_capacity(cleaned.len());
    for pt in cleaned {
        if let Some(last) = deduped.last_mut() {
            if (last.source_progress - pt.source_progress).abs() < 1e-4 {
                last.speed = pt.speed;
                continue;
            }
        }
        deduped.push(pt);
    }
    if deduped.len() < 2 {
        return None;
    }
    if let Some(first) = deduped.first_mut() {
        first.source_progress = 0.0;
    }
    if let Some(last) = deduped.last_mut() {
        last.source_progress = 1.0;
    }
    Some(deduped)
}

fn effective_points(constant_speed: f32, ramp: Option<&[SpeedPoint]>) -> Vec<SpeedPoint> {
    if let Some(pts) = ramp.and_then(normalize_speed_points) {
        return pts;
    }
    let safe_speed = if constant_speed.is_finite() {
        constant_speed.clamp(MIN_SPEED_RAMP, MAX_SPEED_RAMP)
    } else {
        1.0
    };
    vec![
        SpeedPoint {
            source_progress: 0.0,
            speed: safe_speed,
        },
        SpeedPoint {
            source_progress: 1.0,
            speed: safe_speed,
        },
    ]
}

fn segment_timeline_duration(source_seg_ms: f64, v0: f64, v1: f64) -> f64 {
    if source_seg_ms <= 0.0 {
        return 0.0;
    }
    if (v1 - v0).abs() < 1e-4 {
        source_seg_ms / v0
    } else {
        source_seg_ms * (v1 / v0).ln() / (v1 - v0)
    }
}

/// Evaluates instantaneous playback speed at normalized curve position `progress in [0.0..=1.0]`.
pub fn evaluate_speed_at_progress(
    constant_speed: f32,
    ramp: Option<&[SpeedPoint]>,
    progress: f32,
) -> f32 {
    let pts = effective_points(constant_speed, ramp);
    let p = if progress.is_finite() {
        progress.clamp(0.0, 1.0)
    } else {
        0.0
    };
    for win in pts.windows(2) {
        let a = win[0];
        let b = win[1];
        if p <= b.source_progress {
            let span = (b.source_progress - a.source_progress).max(1e-6);
            let frac = ((p - a.source_progress) / span).clamp(0.0, 1.0);
            return a.speed + (b.speed - a.speed) * frac;
        }
    }
    pts.last().map(|pt| pt.speed).unwrap_or(1.0)
}

/// Integrates exact timeline duration (in ms) for `source_span_ms` under `constant_speed` or `ramp`.
pub fn compute_ramp_duration_ms(
    source_span_ms: u64,
    constant_speed: f32,
    ramp: Option<&[SpeedPoint]>,
) -> u64 {
    if source_span_ms == 0 {
        return 1;
    }
    let pts = effective_points(constant_speed, ramp);
    let span = source_span_ms as f64;
    let total_tl: f64 = pts
        .windows(2)
        .map(|w| {
            let dp = (w[1].source_progress - w[0].source_progress).max(0.0) as f64;
            segment_timeline_duration(dp * span, w[0].speed as f64, w[1].speed as f64)
        })
        .sum();
    total_tl.round().max(1.0) as u64
}

/// Maps local forward source offset (`0..=source_span_ms`) to forward timeline offset (`0..=duration_ms`).
pub fn map_forward_source_to_timeline_ms(
    forward_source_offset_ms: u64,
    source_span_ms: u64,
    constant_speed: f32,
    ramp: Option<&[SpeedPoint]>,
) -> u64 {
    if source_span_ms == 0 || forward_source_offset_ms == 0 {
        return 0;
    }
    let span = source_span_ms as f64;
    let target_p = ((forward_source_offset_ms.min(source_span_ms)) as f64 / span).clamp(0.0, 1.0);
    let pts = effective_points(constant_speed, ramp);
    let mut tl_acc = 0.0_f64;

    for w in pts.windows(2) {
        let p0 = w[0].source_progress as f64;
        let p1 = w[1].source_progress as f64;
        let v0 = w[0].speed as f64;
        let v1 = w[1].speed as f64;
        let dp = (p1 - p0).max(0.0);
        if target_p >= p1 {
            tl_acc += segment_timeline_duration(dp * span, v0, v1);
        } else if target_p > p0 {
            let sub_dp = target_p - p0;
            let u = if dp > 1e-9 { sub_dp / dp } else { 0.0 };
            let v_at = v0 + (v1 - v0) * u;
            tl_acc += segment_timeline_duration(sub_dp * span, v0, v_at);
            break;
        } else {
            break;
        }
    }
    tl_acc.round().max(0.0) as u64
}

/// Maps local timeline offset (`0..=timeline_duration_ms`) into clip source offset (`0..=source_span_ms`)
/// from `source_in_ms`, accounting for `speed_ramp` and `reversed`.
pub fn map_timeline_to_source_offset_ms(
    local_timeline_ms: u64,
    source_span_ms: u64,
    constant_speed: f32,
    ramp: Option<&[SpeedPoint]>,
    reversed: bool,
) -> u64 {
    if source_span_ms == 0 {
        return 0;
    }
    let pts = effective_points(constant_speed, ramp);
    let span = source_span_ms as f64;
    let seg_durations: Vec<f64> = pts
        .windows(2)
        .map(|w| {
            let dp = (w[1].source_progress - w[0].source_progress).max(0.0) as f64;
            segment_timeline_duration(dp * span, w[0].speed as f64, w[1].speed as f64)
        })
        .collect();
    let total_tl: f64 = seg_durations.iter().sum();
    if total_tl <= 0.0 || local_timeline_ms == 0 {
        return if reversed { source_span_ms } else { 0 };
    }
    let rounded_dur = total_tl.round().max(1.0) as u64;
    if local_timeline_ms >= rounded_dur {
        return if reversed { 0 } else { source_span_ms };
    }

    let clamped_tl = (local_timeline_ms as f64).clamp(0.0, total_tl);
    let mut elapsed = 0.0_f64;
    let mut forward_p = 1.0_f64;

    for (idx, w) in pts.windows(2).enumerate() {
        let seg_tl = seg_durations[idx];
        let p0 = w[0].source_progress as f64;
        let p1 = w[1].source_progress as f64;
        let v0 = w[0].speed as f64;
        let v1 = w[1].speed as f64;
        if clamped_tl <= elapsed + seg_tl || idx + 1 == pts.len() - 1 {
            let r = if seg_tl > 1e-9 {
                ((clamped_tl - elapsed) / seg_tl).clamp(0.0, 1.0)
            } else {
                0.0
            };
            let u = if (v1 - v0).abs() < 1e-4 {
                r
            } else {
                let v_at = v0 * (v1 / v0).powf(r);
                ((v_at - v0) / (v1 - v0)).clamp(0.0, 1.0)
            };
            forward_p = p0 + (p1 - p0) * u;
            break;
        }
        elapsed += seg_tl;
    }

    let forward_offset = (forward_p.clamp(0.0, 1.0) * span).round() as u64;
    if reversed {
        source_span_ms.saturating_sub(forward_offset)
    } else {
        forward_offset
    }
}

/// Splits an optional speed curve at normalized source fraction `split_p in (0.0 .. 1.0)`
/// into left `[0..split_p]` and right `[split_p..1]` curves.
pub fn split_speed_ramp_at(
    ramp: Option<&[SpeedPoint]>,
    split_p: f32,
) -> (Option<Vec<SpeedPoint>>, Option<Vec<SpeedPoint>>) {
    let Some(pts) = ramp.and_then(normalize_speed_points) else {
        return (None, None);
    };
    let s = split_p.clamp(0.01, 0.99);
    let v_split = evaluate_speed_at_progress(1.0, Some(&pts), s);

    let mut left: Vec<SpeedPoint> = pts
        .iter()
        .filter(|p| p.source_progress < s - 1e-4)
        .map(|p| SpeedPoint {
            source_progress: (p.source_progress / s).clamp(0.0, 1.0),
            speed: p.speed,
        })
        .collect();
    left.push(SpeedPoint {
        source_progress: 1.0,
        speed: v_split,
    });

    let mut right: Vec<SpeedPoint> = vec![SpeedPoint {
        source_progress: 0.0,
        speed: v_split,
    }];
    let right_span = (1.0 - s).max(1e-4);
    for p in pts.iter().filter(|p| p.source_progress > s + 1e-4) {
        right.push(SpeedPoint {
            source_progress: ((p.source_progress - s) / right_span).clamp(0.0, 1.0),
            speed: p.speed,
        });
    }

    (normalize_speed_points(&left), normalize_speed_points(&right))
}
