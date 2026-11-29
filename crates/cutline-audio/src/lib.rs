use serde::{Deserialize, Serialize};

/// Represents a detected audio beat timestamp and normalized beat strength.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct BeatMarker {
    pub time_ms: u64,
    pub strength: f32,
}

#[cfg(test)]
mod tests {
    use super::BeatMarker;

    #[test]
    fn beat_marker_constructs() {
        let marker = BeatMarker {
            time_ms: 1250,
            strength: 0.85,
        };
        assert_eq!(marker.time_ms, 1250);
        assert!((marker.strength - 0.85).abs() < f32::EPSILON);
    }
}
