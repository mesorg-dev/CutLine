use std::fs::File;
use std::io::BufReader;
use std::path::Path;
use std::time::Duration;

use cutline_core::{Project, TrackKind};
use rodio::{Decoder, DeviceSinkBuilder, MixerDeviceSink, Player, Source};

pub struct AudioPlaybackManager {
    _sink: Option<MixerDeviceSink>,
    players: Vec<Player>,
    is_playing: bool,
}

impl AudioPlaybackManager {
    pub fn new() -> Self {
        let sink = DeviceSinkBuilder::open_default_sink().ok();
        Self {
            _sink: sink,
            players: Vec::new(),
            is_playing: false,
        }
    }

    pub fn start_playback(&mut self, project: &Project, playhead_ms: u64) {
        self.stop();
        let Some(sink) = &self._sink else {
            return;
        };

        for track in &project.tracks {
            if track.kind != TrackKind::Audio || track.muted {
                continue;
            }
            for clip in &track.clips {
                let clip_end = clip.timeline_end_ms();
                if playhead_ms >= clip_end {
                    continue;
                }
                let Some(asset) = project.assets.iter().find(|a| a.id == clip.asset_id) else {
                    continue;
                };
                let path = Path::new(&asset.source_path);
                let Ok(file) = File::open(path) else {
                    continue;
                };
                let Ok(decoder) = Decoder::try_from(BufReader::new(file)) else {
                    continue;
                };

                let player = Player::connect_new(sink.mixer());

                if playhead_ms < clip.timeline_start_ms {
                    let delay_ms = clip.timeline_start_ms - playhead_ms;
                    let src = decoder
                        .skip_duration(Duration::from_millis(clip.source_in_ms))
                        .take_duration(Duration::from_millis(clip.timeline_duration_ms()))
                        .delay(Duration::from_millis(delay_ms));
                    player.append(src);
                } else {
                    let offset_in_clip = playhead_ms - clip.timeline_start_ms;
                    let source_pos = clip.source_in_ms + offset_in_clip;
                    let remaining = clip_end - playhead_ms;
                    let src = decoder
                        .skip_duration(Duration::from_millis(source_pos))
                        .take_duration(Duration::from_millis(remaining));
                    player.append(src);
                }

                player.play();
                self.players.push(player);
            }
        }

        self.is_playing = true;
    }

    pub fn stop(&mut self) {
        for p in self.players.drain(..) {
            p.stop();
        }
        self.is_playing = false;
    }

    #[allow(dead_code)]
    pub fn is_playing(&self) -> bool {
        self.is_playing
    }
}
