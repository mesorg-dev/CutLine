use std::collections::HashSet;

use serde::{Deserialize, Serialize};

use crate::error::CoreError;

/// Package category inside the downloadable Cutline catalog.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum EffectKind {
    Effect,
    Transition,
}

/// Typed slider parameter specification declared in `manifest.toml`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EffectParamSpec {
    pub key: String,
    pub label: String,
    pub default: f32,
    pub min: f32,
    pub max: f32,
    pub step: f32,
}

/// Parsed and validated `manifest.toml` describing an effect or transition package.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EffectManifest {
    pub id: String,
    pub name: String,
    pub kind: EffectKind,
    pub version: String,
    pub category: String,
    pub description: String,
    pub shader_glsl: String,
    pub shader_wgsl: String,
    #[serde(default)]
    pub params: Vec<EffectParamSpec>,
}

/// Single package descriptor in `effects-catalog/index.json`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CatalogEntry {
    pub id: String,
    pub name: String,
    pub kind: EffectKind,
    pub description: String,
    pub version: String,
    pub size_bytes: u64,
    pub files: Vec<String>,
    pub category: String,
}

/// Root registry parsed from `effects-catalog/index.json`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CatalogIndex {
    #[serde(default = "default_schema_version")]
    pub schema_version: u32,
    pub packages: Vec<CatalogEntry>,
}

const fn default_schema_version() -> u32 {
    1
}

/// Parses and validates an effect/transition `manifest.toml` document.
pub fn parse_effect_manifest(toml_str: &str) -> Result<EffectManifest, CoreError> {
    let manifest: EffectManifest = toml::from_str(toml_str)
        .map_err(|err| CoreError::InvalidEffectManifest(err.to_string()))?;

    if manifest.id.trim().is_empty() {
        return Err(CoreError::InvalidEffectManifest(
            "manifest id must not be empty".to_string(),
        ));
    }
    if manifest.name.trim().is_empty() {
        return Err(CoreError::InvalidEffectManifest(
            "manifest name must not be empty".to_string(),
        ));
    }
    if manifest.version.trim().is_empty() {
        return Err(CoreError::InvalidEffectManifest(
            "manifest version must not be empty".to_string(),
        ));
    }
    if manifest.shader_glsl.trim().is_empty() || manifest.shader_wgsl.trim().is_empty() {
        return Err(CoreError::InvalidEffectManifest(
            "manifest must specify both shader_glsl and shader_wgsl".to_string(),
        ));
    }
    if manifest.params.len() > 8 {
        return Err(CoreError::InvalidEffectManifest(
            "at most 8 shader parameters are supported".to_string(),
        ));
    }

    let mut seen_keys = HashSet::new();
    for param in &manifest.params {
        if param.key.trim().is_empty() || param.label.trim().is_empty() {
            return Err(CoreError::InvalidEffectManifest(
                "parameter key and label must not be empty".to_string(),
            ));
        }
        if !seen_keys.insert(param.key.as_str()) {
            return Err(CoreError::InvalidEffectManifest(format!(
                "duplicate parameter key: {}",
                param.key
            )));
        }
        if !param.min.is_finite()
            || !param.max.is_finite()
            || !param.default.is_finite()
            || !param.step.is_finite()
        {
            return Err(CoreError::InvalidEffectManifest(format!(
                "parameter '{}' contains non-finite numeric values",
                param.key
            )));
        }
        if param.min >= param.max {
            return Err(CoreError::InvalidEffectManifest(format!(
                "parameter '{}' must have min < max",
                param.key
            )));
        }
        if param.default < param.min || param.default > param.max {
            return Err(CoreError::InvalidEffectManifest(format!(
                "parameter '{}' default must lie within [min..max]",
                param.key
            )));
        }
        if param.step <= 0.0 {
            return Err(CoreError::InvalidEffectManifest(format!(
                "parameter '{}' step must be > 0",
                param.key
            )));
        }
    }

    Ok(manifest)
}

/// Parses and validates a catalog `index.json` document.
pub fn parse_catalog_index(json_str: &str) -> Result<CatalogIndex, CoreError> {
    let index: CatalogIndex = serde_json::from_str(json_str)
        .map_err(|err| CoreError::InvalidCatalogIndex(err.to_string()))?;

    let mut seen_ids = HashSet::new();
    for entry in &index.packages {
        if entry.id.trim().is_empty() || entry.name.trim().is_empty() {
            return Err(CoreError::InvalidCatalogIndex(
                "catalog entry id and name must not be empty".to_string(),
            ));
        }
        if !seen_ids.insert(entry.id.as_str()) {
            return Err(CoreError::InvalidCatalogIndex(format!(
                "duplicate catalog package id: {}",
                entry.id
            )));
        }
        if entry.version.trim().is_empty() {
            return Err(CoreError::InvalidCatalogIndex(format!(
                "package '{}' version must not be empty",
                entry.id
            )));
        }
        if entry.size_bytes == 0 {
            return Err(CoreError::InvalidCatalogIndex(format!(
                "package '{}' size_bytes must be > 0",
                entry.id
            )));
        }
        if entry.files.is_empty() || entry.files.iter().any(|f| f.trim().is_empty()) {
            return Err(CoreError::InvalidCatalogIndex(format!(
                "package '{}' must list at least one non-empty file path",
                entry.id
            )));
        }
    }

    Ok(index)
}
