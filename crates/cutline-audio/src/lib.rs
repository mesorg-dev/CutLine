pub mod beats;
pub mod decoder;
pub mod error;

pub use beats::{
    analyze_audio, build_waveform_peaks, detect_beats, filter_beats, AudioAnalysis, BeatFocus,
    BeatMarker, FFT_HOP_SIZE, FFT_WINDOW_SIZE,
};
pub use decoder::{decode_audio_mono, DecodedAudio};
pub use error::AudioError;

#[cfg(test)]
mod tests {
    use std::f32::consts::PI;
    use std::fs::File;
    use std::io::Write;
    use std::path::PathBuf;

    use super::*;

    fn generate_kick_track(
        sample_rate: u32,
        duration_sec: f32,
        beat_times_ms: &[(u64, f32)],
    ) -> Vec<f32> {
        let total_samples = (sample_rate as f32 * duration_sec) as usize;
        let mut samples = vec![0.0_f32; total_samples];

        for &(beat_ms, amp) in beat_times_ms {
            let start = (beat_ms as usize * sample_rate as usize) / 1000;
            let kick_len = (0.09 * sample_rate as f32) as usize;
            for i in 0..kick_len {
                if start + i >= total_samples {
                    break;
                }
                let t = i as f32 / sample_rate as f32;
                // Exponentially decaying 75 Hz sinusoidal kick body.
                let env = (-t * 42.0).exp();
                let freq = 75.0 + 90.0 * (-t * 60.0).exp();
                samples[start + i] += amp * env * (2.0 * PI * freq * t).sin();
            }
        }

        for sample in &mut samples {
            *sample = sample.clamp(-1.0, 1.0);
        }
        samples
    }

    fn write_test_wav(path: &PathBuf, sample_rate: u32, samples: &[f32]) {
        let num_channels: u16 = 1;
        let bits_per_sample: u16 = 16;
        let byte_rate = sample_rate * num_channels as u32 * (bits_per_sample / 8) as u32;
        let block_align = num_channels * (bits_per_sample / 8);
        let data_size = (samples.len() * 2) as u32;
        let riff_size = 36 + data_size;

        let mut file = File::create(path).expect("create temp wav");
        file.write_all(b"RIFF").unwrap();
        file.write_all(&riff_size.to_le_bytes()).unwrap();
        file.write_all(b"WAVE").unwrap();
        file.write_all(b"fmt ").unwrap();
        file.write_all(&16u32.to_le_bytes()).unwrap();
        file.write_all(&1u16.to_le_bytes()).unwrap(); // PCM
        file.write_all(&num_channels.to_le_bytes()).unwrap();
        file.write_all(&sample_rate.to_le_bytes()).unwrap();
        file.write_all(&byte_rate.to_le_bytes()).unwrap();
        file.write_all(&block_align.to_le_bytes()).unwrap();
        file.write_all(&bits_per_sample.to_le_bytes()).unwrap();
        file.write_all(b"data").unwrap();
        file.write_all(&data_size.to_le_bytes()).unwrap();
        for &s in samples {
            let pcm = (s.clamp(-1.0, 1.0) * i16::MAX as f32) as i16;
            file.write_all(&pcm.to_le_bytes()).unwrap();
        }
    }

    #[test]
    fn detect_beats_finds_120_bpm_kicks_within_35ms() {
        let sample_rate = 44_100;
        let expected_ms: Vec<u64> = (1..=10).map(|i| i * 500).collect();
        let beats_spec: Vec<(u64, f32)> = expected_ms.iter().map(|&t| (t, 0.9)).collect();
        let samples = generate_kick_track(sample_rate, 6.0, &beats_spec);

        let (detected, estimated_bpm) = detect_beats(&samples, sample_rate, BeatFocus::Bass);
        assert!(
            detected.len() >= expected_ms.len(),
            "expected at least {} beats, got {}",
            expected_ms.len(),
            detected.len()
        );

        for target in &expected_ms {
            let closest = detected
                .iter()
                .map(|b| b.time_ms.abs_diff(*target))
                .min()
                .unwrap();
            assert!(
                closest <= 35,
                "beat at {target}ms missed by {closest}ms (detected: {detected:?})"
            );
        }

        let bpm = estimated_bpm.expect("BPM should be estimated for 120 BPM track");
        assert!(
            (bpm - 120.0).abs() <= 4.0,
            "expected BPM near 120, got {bpm}"
        );
    }

    #[test]
    fn filter_beats_responds_to_sensitivity_and_min_interval() {
        let sample_rate = 44_100;
        // Strong kicks every 1000ms + weaker kicks on off-beats (+500ms).
        let mut beats_spec = Vec::new();
        for i in 1..=8 {
            let t = i * 500;
            let amp = if i % 2 == 0 { 0.95 } else { 0.25 };
            beats_spec.push((t, amp));
        }
        let samples = generate_kick_track(sample_rate, 5.0, &beats_spec);
        let (raw, _) = detect_beats(&samples, sample_rate, BeatFocus::Bass);

        let high_sens = filter_beats(&raw, 0.95, 150);
        let low_sens = filter_beats(&raw, 0.05, 150);
        assert!(
            high_sens.len() > low_sens.len(),
            "high sensitivity ({}) should yield more beats than low sensitivity ({})",
            high_sens.len(),
            low_sens.len()
        );

        // Verify min_interval_ms keeps the stronger of two closely-spaced beats.
        let synthetic = vec![
            BeatMarker {
                time_ms: 1000,
                strength: 0.4,
            },
            BeatMarker {
                time_ms: 1080,
                strength: 0.9,
            },
            BeatMarker {
                time_ms: 1500,
                strength: 0.8,
            },
        ];
        let spaced = filter_beats(&synthetic, 1.0, 150);
        assert_eq!(spaced.len(), 2);
        assert_eq!(spaced[0].time_ms, 1080);
        assert_eq!(spaced[1].time_ms, 1500);
    }

    #[test]
    fn decode_and_analyze_wav_file() {
        let sample_rate = 44_100;
        let expected: Vec<(u64, f32)> = (1..=8).map(|i| (i * 500, 0.85)).collect();
        let samples = generate_kick_track(sample_rate, 5.0, &expected);

        let wav_path = std::env::temp_dir().join("cutline_audio_step2_test.wav");
        write_test_wav(&wav_path, sample_rate, &samples);

        let analysis = analyze_audio(&wav_path, BeatFocus::Bass, 20).expect("WAV analysis");
        let _ = std::fs::remove_file(&wav_path);

        assert_eq!(analysis.sample_rate, sample_rate);
        assert!((4950..=5050).contains(&analysis.duration_ms));
        assert!(!analysis.waveform_peaks.is_empty());
        assert!(analysis
            .waveform_peaks
            .iter()
            .all(|&p| (0.0..=1.0).contains(&p)));
        assert!(!analysis.raw_beats.is_empty());
        assert!(analysis.estimated_bpm.is_some());
    }
}
