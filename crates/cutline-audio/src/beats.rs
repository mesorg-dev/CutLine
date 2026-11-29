use std::f32::consts::PI;
use std::path::Path;

use rustfft::{num_complex::Complex, FftPlanner};
use serde::{Deserialize, Serialize};

use crate::decoder::decode_audio_mono;
use crate::error::AudioError;

pub const FFT_WINDOW_SIZE: usize = 1024;
pub const FFT_HOP_SIZE: usize = 512;

/// Represents a detected audio beat timestamp and normalized beat strength (`0.0..=1.0`).
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct BeatMarker {
    pub time_ms: u64,
    pub strength: f32,
}

/// Frequency emphasis mode for beat/onset detection.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum BeatFocus {
    /// Emphasizes 40–200 Hz (kick/bass) for beat-synced video edits.
    Bass,
    /// Uses the full audible spectrum.
    All,
}

/// Complete waveform and beat analysis for an audio file.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AudioAnalysis {
    pub duration_ms: u64,
    pub sample_rate: u32,
    pub estimated_bpm: Option<f32>,
    pub waveform_peaks: Vec<f32>,
    pub raw_beats: Vec<BeatMarker>,
}

/// Splits mono PCM samples into equal windows and returns normalized peak amplitudes (`0.0..=1.0`).
pub fn build_waveform_peaks(samples: &[f32], sample_rate: u32, peaks_per_second: u32) -> Vec<f32> {
    if samples.is_empty() || sample_rate == 0 || peaks_per_second == 0 {
        return Vec::new();
    }

    let samples_per_peak = ((sample_rate as f64) / (peaks_per_second as f64))
        .round()
        .max(1.0) as usize;

    let mut peaks = Vec::with_capacity(samples.len().div_ceil(samples_per_peak));
    let mut global_max = 0.0_f32;

    for chunk in samples.chunks(samples_per_peak) {
        let peak = chunk
            .iter()
            .fold(0.0_f32, |acc, &sample| acc.max(sample.abs()));
        global_max = global_max.max(peak);
        peaks.push(peak);
    }

    if global_max > 1e-6 {
        for peak in &mut peaks {
            *peak = (*peak / global_max).clamp(0.0, 1.0);
        }
    }

    peaks
}

/// Decodes an audio file and runs waveform extraction plus FFT onset/beat detection.
pub fn analyze_audio(
    path: &Path,
    focus: BeatFocus,
    peaks_per_second: u32,
) -> Result<AudioAnalysis, AudioError> {
    let decoded = decode_audio_mono(path)?;
    let waveform_peaks =
        build_waveform_peaks(&decoded.samples, decoded.sample_rate, peaks_per_second);
    let (raw_beats, estimated_bpm) =
        detect_beats(&decoded.samples, decoded.sample_rate, focus);

    Ok(AudioAnalysis {
        duration_ms: decoded.duration_ms,
        sample_rate: decoded.sample_rate,
        estimated_bpm,
        waveform_peaks,
        raw_beats,
    })
}

/// Detects onset/beat candidates and estimates tempo (60–200 BPM) from mono PCM samples.
pub fn detect_beats(
    samples: &[f32],
    sample_rate: u32,
    focus: BeatFocus,
) -> (Vec<BeatMarker>, Option<f32>) {
    if samples.len() < FFT_WINDOW_SIZE || sample_rate == 0 {
        return (Vec::new(), None);
    }

    let mut planner = FftPlanner::<f32>::new();
    let fft = planner.plan_fft_forward(FFT_WINDOW_SIZE);

    let hann: Vec<f32> = (0..FFT_WINDOW_SIZE)
        .map(|i| 0.5 * (1.0 - (2.0 * PI * i as f32 / (FFT_WINDOW_SIZE - 1) as f32).cos()))
        .collect();

    let nyquist_bins = FFT_WINDOW_SIZE / 2;
    let bin_hz = sample_rate as f32 / FFT_WINDOW_SIZE as f32;
    let bin_weights: Vec<f32> = (0..=nyquist_bins)
        .map(|bin| match focus {
            BeatFocus::All => 1.0,
            BeatFocus::Bass => {
                let freq = bin as f32 * bin_hz;
                if (40.0..=200.0).contains(&freq) {
                    1.0
                } else if (25.0..=320.0).contains(&freq) {
                    0.35
                } else {
                    0.02
                }
            }
        })
        .collect();

    let frame_count = (samples.len() - FFT_WINDOW_SIZE) / FFT_HOP_SIZE + 1;
    let mut flux = Vec::with_capacity(frame_count);
    let mut prev_mag = vec![0.0_f32; nyquist_bins + 1];
    let mut curr_mag = vec![0.0_f32; nyquist_bins + 1];
    let mut buffer = vec![Complex::new(0.0_f32, 0.0_f32); FFT_WINDOW_SIZE];

    for frame_idx in 0..frame_count {
        let start = frame_idx * FFT_HOP_SIZE;
        for i in 0..FFT_WINDOW_SIZE {
            buffer[i] = Complex::new(samples[start + i] * hann[i], 0.0);
        }

        fft.process(&mut buffer);

        let mut frame_flux = 0.0_f32;
        for bin in 1..=nyquist_bins {
            // Mild log compression preserves quieter percussive transients alongside loud drops.
            let mag = (1.0 + buffer[bin].norm()).ln();
            curr_mag[bin] = mag;
            let diff = mag - prev_mag[bin];
            if diff > 0.0 {
                frame_flux += diff * bin_weights[bin];
            }
        }

        std::mem::swap(&mut prev_mag, &mut curr_mag);
        flux.push(if frame_idx == 0 { 0.0 } else { frame_flux });
    }

    let max_flux = flux.iter().copied().fold(0.0_f32, f32::max);
    if max_flux <= 1e-6 {
        return (Vec::new(), None);
    }

    // Local adaptive threshold over ~350ms neighborhood + small silence floor.
    let half_win = ((0.18 * sample_rate as f32) / FFT_HOP_SIZE as f32)
        .round()
        .clamp(4.0, 32.0) as usize;
    let global_floor = max_flux * 0.03;
    let threshold_multiplier = 1.35_f32;

    let mut candidates: Vec<(usize, f32)> = Vec::new();
    let mut max_excess = 0.0_f32;

    for i in 1..flux.len().saturating_sub(1) {
        let lo = i.saturating_sub(half_win);
        let hi = (i + half_win + 1).min(flux.len());
        let local_mean = flux[lo..hi].iter().sum::<f32>() / (hi - lo) as f32;
        let threshold = local_mean * threshold_multiplier + global_floor;

        let val = flux[i];
        if val <= threshold {
            continue;
        }

        // Strict local peak in a 5-frame neighborhood (~58ms at 44.1 kHz) to prevent double triggers.
        let peak_lo = i.saturating_sub(2);
        let peak_hi = (i + 3).min(flux.len());
        let is_local_max = flux[peak_lo..peak_hi]
            .iter()
            .enumerate()
            .all(|(offset, &other)| {
                let idx = peak_lo + offset;
                if idx < i {
                    val > other
                } else if idx > i {
                    val >= other
                } else {
                    true
                }
            });

        if is_local_max {
            let excess = val - threshold;
            max_excess = max_excess.max(excess);
            candidates.push((i, excess));
        }
    }

    if max_excess <= 1e-6 {
        return (Vec::new(), None);
    }

    const BASELINE_KEEP_STRENGTH: f32 = 0.08;
    let raw_beats: Vec<BeatMarker> = candidates
        .into_iter()
        .filter_map(|(frame_idx, excess)| {
            let strength = (excess / max_excess).clamp(0.0, 1.0);
            if strength < BASELINE_KEEP_STRENGTH {
                return None;
            }
            // Frame center timestamp aligns onset detection closely with signal attack.
            let center_sample = frame_idx * FFT_HOP_SIZE + FFT_WINDOW_SIZE / 2;
            let time_ms = ((center_sample as u128 * 1000) / sample_rate as u128) as u64;
            Some(BeatMarker { time_ms, strength })
        })
        .collect();

    let estimated_bpm = estimate_bpm(&raw_beats);
    (raw_beats, estimated_bpm)
}

/// Filters pre-computed beat candidates by sensitivity (`0.0..=1.0`) and minimum spacing.
///
/// Higher `sensitivity` yields more beat markers; `0.0` keeps only the strongest drops.
/// When two beats fall closer than `min_interval_ms`, the stronger beat is retained.
pub fn filter_beats(
    raw_beats: &[BeatMarker],
    sensitivity: f32,
    min_interval_ms: u64,
) -> Vec<BeatMarker> {
    let clamped = sensitivity.clamp(0.0, 1.0);
    let min_strength = (1.0 - clamped) * 0.80;

    let mut filtered: Vec<BeatMarker> = raw_beats
        .iter()
        .copied()
        .filter(|beat| beat.strength >= min_strength)
        .collect();

    filtered.sort_by_key(|beat| beat.time_ms);

    if min_interval_ms == 0 || filtered.len() <= 1 {
        return filtered;
    }

    let mut result: Vec<BeatMarker> = Vec::with_capacity(filtered.len());
    for beat in filtered {
        if let Some(last) = result.last_mut() {
            if beat.time_ms.saturating_sub(last.time_ms) < min_interval_ms {
                if beat.strength > last.strength {
                    *last = beat;
                }
                continue;
            }
        }
        result.push(beat);
    }

    result
}

/// Estimates tempo in 60–200 BPM from inter-onset intervals using a smoothed BPM histogram.
fn estimate_bpm(beats: &[BeatMarker]) -> Option<f32> {
    let strong: Vec<BeatMarker> = beats
        .iter()
        .copied()
        .filter(|b| b.strength >= 0.35)
        .collect();
    let source = if strong.len() >= 4 { &strong } else { beats };
    if source.len() < 4 {
        return None;
    }

    const MIN_BPM: usize = 60;
    const MAX_BPM: usize = 200;
    let mut histogram = [0.0_f32; MAX_BPM + 1];
    let mut interval_votes = 0usize;

    for i in 0..source.len() {
        for j in (i + 1)..(i + 3).min(source.len()) {
            let dt_ms = source[j].time_ms.saturating_sub(source[i].time_ms);
            if !(250..=1500).contains(&dt_ms) {
                continue;
            }

            let mut bpm = 60_000.0_f32 / dt_ms as f32;
            while bpm < MIN_BPM as f32 {
                bpm *= 2.0;
            }
            while bpm > MAX_BPM as f32 {
                bpm *= 0.5;
            }

            let center = bpm.round() as isize;
            let weight = (source[i].strength + source[j].strength) * 0.5;
            for offset in -2..=2 {
                let bin = center + offset;
                if (MIN_BPM as isize..=MAX_BPM as isize).contains(&bin) {
                    let kernel = match offset.abs() {
                        0 => 1.0,
                        1 => 0.6,
                        _ => 0.25,
                    };
                    histogram[bin as usize] += weight * kernel;
                }
            }
            interval_votes += 1;
        }
    }

    if interval_votes < 3 {
        return None;
    }

    let (best_bpm, _) = histogram
        .iter()
        .enumerate()
        .skip(MIN_BPM)
        .max_by(|(_, a), (_, b)| a.total_cmp(b))?;

    Some(best_bpm as f32)
}
