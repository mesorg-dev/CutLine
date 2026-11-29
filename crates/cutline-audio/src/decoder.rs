use std::fs::File;
use std::io::ErrorKind;
use std::path::Path;

use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::FormatOptions;
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

use crate::error::AudioError;

/// Decoded mono PCM audio buffer normalized to `-1.0..=1.0`.
#[derive(Debug, Clone, PartialEq)]
pub struct DecodedAudio {
    pub samples: Vec<f32>,
    pub sample_rate: u32,
    pub duration_ms: u64,
}

/// Decodes an audio file (MP3, WAV, FLAC, OGG, M4A/AAC) and mixes channels down to mono `f32`.
pub fn decode_audio_mono(path: &Path) -> Result<DecodedAudio, AudioError> {
    let file = File::open(path)?;
    let mss = MediaSourceStream::new(Box::new(file), Default::default());

    let mut hint = Hint::new();
    if let Some(ext) = path.extension().and_then(|e| e.to_str()) {
        hint.with_extension(ext);
    }

    let probed = symphonia::default::get_probe()
        .format(
            &hint,
            mss,
            &FormatOptions::default(),
            &MetadataOptions::default(),
        )
        .map_err(|err| AudioError::UnsupportedFormat(err.to_string()))?;

    let mut format = probed.format;

    let track = format
        .default_track()
        .filter(|t| t.codec_params.codec != CODEC_TYPE_NULL)
        .or_else(|| {
            format
                .tracks()
                .iter()
                .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
        })
        .ok_or(AudioError::NoAudioTrack)?;

    let track_id = track.id;
    let codec_params = track.codec_params.clone();
    let sample_rate = codec_params
        .sample_rate
        .ok_or_else(|| AudioError::Decode("Audio track is missing sample rate".into()))?;

    let mut decoder = symphonia::default::get_codecs()
        .make(&codec_params, &DecoderOptions::default())
        .map_err(|err| AudioError::UnsupportedFormat(err.to_string()))?;

    let mut mono_samples = Vec::new();
    let mut sample_buf: Option<SampleBuffer<f32>> = None;

    loop {
        let packet = match format.next_packet() {
            Ok(packet) => packet,
            Err(SymphoniaError::IoError(err)) if err.kind() == ErrorKind::UnexpectedEof => break,
            Err(SymphoniaError::ResetRequired) => {
                decoder.reset();
                continue;
            }
            Err(err) => return Err(AudioError::Decode(err.to_string())),
        };

        if packet.track_id() != track_id {
            continue;
        }

        match decoder.decode(&packet) {
            Ok(decoded) => {
                let spec = *decoded.spec();
                let channels = spec.channels.count().max(1);
                let frames = decoded.frames();
                if frames == 0 {
                    continue;
                }

                let buf = sample_buf.get_or_insert_with(|| {
                    SampleBuffer::<f32>::new(decoded.capacity() as u64, spec)
                });
                if buf.capacity() < decoded.capacity() {
                    *buf = SampleBuffer::<f32>::new(decoded.capacity() as u64, spec);
                }

                buf.copy_interleaved_ref(decoded);
                let interleaved = buf.samples();

                mono_samples.reserve(frames);
                for frame in interleaved.chunks_exact(channels) {
                    let sum: f32 = frame.iter().copied().sum();
                    mono_samples.push((sum / channels as f32).clamp(-1.0, 1.0));
                }
            }
            Err(SymphoniaError::DecodeError(_)) => {
                // Skip damaged frames rather than failing the whole track.
                continue;
            }
            Err(SymphoniaError::ResetRequired) => {
                decoder.reset();
            }
            Err(err) => return Err(AudioError::Decode(err.to_string())),
        }
    }

    if mono_samples.is_empty() {
        return Err(AudioError::EmptyAudio);
    }

    let duration_ms = ((mono_samples.len() as u128 * 1000) / sample_rate as u128) as u64;

    Ok(DecodedAudio {
        samples: mono_samples,
        sample_rate,
        duration_ms,
    })
}
