use std::fs;
use std::path::{Path, PathBuf};

use cutline_core::{deserialize_project, serialize_project, Project};
use directories::BaseDirs;

/// Returns `%APPDATA%/Cutline` (or a local fallback if `BaseDirs` is unavailable).
pub fn app_data_dir() -> PathBuf {
    BaseDirs::new()
        .map(|dirs| dirs.config_dir().join("Cutline"))
        .unwrap_or_else(|| PathBuf::from(".cutline_data"))
}

pub fn projects_dir() -> PathBuf {
    app_data_dir().join("projects")
}

pub fn effects_dir() -> PathBuf {
    app_data_dir().join("effects")
}

pub fn logs_dir() -> PathBuf {
    app_data_dir().join("logs")
}

pub fn proxies_dir() -> PathBuf {
    app_data_dir().join("proxies")
}

/// Ensures standard Cutline Desktop data directories exist.
pub fn ensure_data_dirs() {
    for dir in [
        app_data_dir(),
        projects_dir(),
        effects_dir(),
        logs_dir(),
        proxies_dir(),
    ] {
        let _ = fs::create_dir_all(dir);
    }
}

#[derive(Debug, Clone)]
pub struct StoredProjectEntry {
    pub path: PathBuf,
    pub project: Project,
}

/// Returns the default `.cutline.json` path inside `%APPDATA%/Cutline/projects/`.
pub fn default_project_path(project: &Project) -> PathBuf {
    projects_dir().join(format!("{}.cutline.json", project.meta.id))
}

/// Saves a project as `.cutline.json` to `path`.
pub fn save_project_to_path(project: &Project, path: &Path) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Не удалось создать папку: {e}"))?;
    }
    let json = serialize_project(project).map_err(|e| format!("Ошибка сериализации: {e}"))?;
    fs::write(path, json).map_err(|e| format!("Не удалось записать файл: {e}"))
}

/// Loads a `.cutline.json` project from `path`.
pub fn load_project_from_path(path: &Path) -> Result<Project, String> {
    let json = fs::read_to_string(path).map_err(|e| format!("Не удалось прочитать файл: {e}"))?;
    deserialize_project(&json).map_err(|e| format!("Некорректный файл проекта: {e}"))
}

/// Lists all valid `.cutline.json` projects in `dir`, sorted by `updated_at_ms` descending.
pub fn list_projects_in_dir(dir: &Path) -> Vec<StoredProjectEntry> {
    let Ok(entries) = fs::read_dir(dir) else {
        return Vec::new();
    };

    let mut projects = Vec::new();
    for entry in entries.flatten() {
        let path = entry.path();
        let is_cutline = path
            .file_name()
            .and_then(|n| n.to_str())
            .is_some_and(|n| n.ends_with(".cutline.json"));
        if !is_cutline || !path.is_file() {
            continue;
        }
        if let Ok(project) = load_project_from_path(&path) {
            projects.push(StoredProjectEntry { path, project });
        }
    }

    projects.sort_by(|a, b| {
        b.project
            .meta
            .updated_at_ms
            .cmp(&a.project.meta.updated_at_ms)
    });
    projects
}

pub fn delete_project_file(path: &Path) -> Result<(), String> {
    fs::remove_file(path).map_err(|e| format!("Не удалось удалить проект: {e}"))
}

/// Formats an epoch millisecond timestamp into a readable `YYYY-MM-DD HH:MM` UTC string.
pub fn format_epoch_ms(epoch_ms: u64) -> String {
    let secs = (epoch_ms / 1000) as i64;
    let days = secs.div_euclid(86_400);
    let day_secs = secs.rem_euclid(86_400);
    let hour = day_secs / 3_600;
    let minute = (day_secs % 3_600) / 60;

    // Howard Hinnant's civil-from-days algorithm (UTC).
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = if m <= 2 { y + 1 } else { y };

    format!("{year:04}-{m:02}-{d:02} {hour:02}:{minute:02}")
}

#[cfg(test)]
mod tests {
    use super::*;
    use cutline_core::{create_project, ProxyConfig, Resolution, ResolutionPreset};

    #[test]
    fn project_save_list_and_delete_roundtrip() {
        let temp_dir = std::env::temp_dir().join(format!(
            "cutline_desktop_storage_test_{}",
            uuid::Uuid::new_v4()
        ));
        fs::create_dir_all(&temp_dir).unwrap();

        let project = create_project(
            "Desktop Test",
            Resolution::from_preset(ResolutionPreset::Landscape1080),
            60,
            ProxyConfig::default(),
        )
        .unwrap();

        let file_path = temp_dir.join(format!("{}.cutline.json", project.meta.id));
        save_project_to_path(&project, &file_path).unwrap();

        let listed = list_projects_in_dir(&temp_dir);
        assert_eq!(listed.len(), 1);
        assert_eq!(listed[0].project.meta.name, "Desktop Test");
        assert_eq!(listed[0].project.meta.fps, 60);

        delete_project_file(&file_path).unwrap();
        assert!(list_projects_in_dir(&temp_dir).is_empty());

        let _ = fs::remove_dir_all(&temp_dir);
    }

    #[test]
    fn format_epoch_ms_formats_known_timestamp() {
        // 2023-11-14 22:13 UTC
        assert_eq!(format_epoch_ms(1_700_000_000_000), "2023-11-14 22:13");
    }
}
