use std::collections::HashMap;
use std::fs;
use std::sync::mpsc;

use cutline_core::{
    parse_catalog_index, parse_effect_manifest, CatalogEntry, CatalogIndex, EffectKind,
    EffectManifest,
};
use eframe::egui;

use crate::storage::effects_dir;

pub const CATALOG_BASE_URL: &str =
    "https://raw.githubusercontent.com/mesorg-dev/CutLine/main/effects-catalog";

#[derive(Debug, Clone)]
pub struct InstalledEffect {
    pub manifest: EffectManifest,
    pub wgsl_source: String,
}

enum StoreEvent {
    CatalogLoaded(Result<CatalogIndex, String>),
    PackageInstalled {
        id: String,
        result: Box<Result<InstalledEffect, String>>,
    },
}

pub struct EffectsStore {
    pub catalog: Option<CatalogIndex>,
    pub installed: HashMap<String, InstalledEffect>,
    pub loading_catalog: bool,
    pub downloading_id: Option<String>,
    pub status_message: Option<String>,
    tx: mpsc::Sender<StoreEvent>,
    rx: mpsc::Receiver<StoreEvent>,
}

impl EffectsStore {
    pub fn new() -> Self {
        let (tx, rx) = mpsc::channel();
        let mut store = Self {
            catalog: None,
            installed: HashMap::new(),
            loading_catalog: false,
            downloading_id: None,
            status_message: None,
            tx,
            rx,
        };
        store.reload_installed();
        store
    }

    pub fn reload_installed(&mut self) {
        self.installed.clear();
        let root = effects_dir();
        let Ok(entries) = fs::read_dir(root) else {
            return;
        };
        for entry in entries.flatten() {
            let dir = entry.path();
            if !dir.is_dir() {
                continue;
            }
            let manifest_path = dir.join("manifest.toml");
            let wgsl_path = dir.join("shader.wgsl");
            let Ok(toml_str) = fs::read_to_string(&manifest_path) else {
                continue;
            };
            let Ok(wgsl_source) = fs::read_to_string(&wgsl_path) else {
                continue;
            };
            if let Ok(manifest) = parse_effect_manifest(&toml_str) {
                self.installed.insert(
                    manifest.id.clone(),
                    InstalledEffect {
                        manifest,
                        wgsl_source,
                    },
                );
            }
        }
    }

    pub fn fetch_catalog(&mut self, ctx: &egui::Context) {
        if self.loading_catalog {
            return;
        }
        self.loading_catalog = true;
        self.status_message = None;
        let tx = self.tx.clone();
        let ctx = ctx.clone();

        std::thread::spawn(move || {
            let url = format!("{CATALOG_BASE_URL}/index.json");
            let result = (|| -> Result<CatalogIndex, String> {
                let body = reqwest::blocking::get(&url)
                    .map_err(|e| format!("Ошибка сети: {e}"))?
                    .error_for_status()
                    .map_err(|e| format!("HTTP ошибка: {e}"))?
                    .text()
                    .map_err(|e| format!("Ошибка чтения ответа: {e}"))?;
                parse_catalog_index(&body).map_err(|e| format!("Ошибка каталога: {e}"))
            })();
            let _ = tx.send(StoreEvent::CatalogLoaded(result));
            ctx.request_repaint();
        });
    }

    pub fn download_package(&mut self, entry: &CatalogEntry, ctx: &egui::Context) {
        if self.downloading_id.is_some() {
            return;
        }
        let id = entry.id.clone();
        self.downloading_id = Some(id.clone());
        self.status_message = None;
        let tx = self.tx.clone();
        let ctx = ctx.clone();

        std::thread::spawn(move || {
            let result = (|| -> Result<InstalledEffect, String> {
                let manifest_url = format!("{CATALOG_BASE_URL}/effects/{id}/manifest.toml");
                let wgsl_url = format!("{CATALOG_BASE_URL}/effects/{id}/shader.wgsl");

                let manifest_str = reqwest::blocking::get(&manifest_url)
                    .map_err(|e| format!("Ошибка загрузки manifest.toml: {e}"))?
                    .error_for_status()
                    .map_err(|e| format!("HTTP ошибка manifest.toml: {e}"))?
                    .text()
                    .map_err(|e| format!("Ошибка текста manifest.toml: {e}"))?;

                let manifest = parse_effect_manifest(&manifest_str)
                    .map_err(|e| format!("Некорректный манифест: {e}"))?;

                let wgsl_source = reqwest::blocking::get(&wgsl_url)
                    .map_err(|e| format!("Ошибка загрузки shader.wgsl: {e}"))?
                    .error_for_status()
                    .map_err(|e| format!("HTTP ошибка shader.wgsl: {e}"))?
                    .text()
                    .map_err(|e| format!("Ошибка текста shader.wgsl: {e}"))?;

                crate::renderer::validate_catalog_wgsl(&wgsl_source)?;

                let pkg_dir = effects_dir().join(&id);
                fs::create_dir_all(&pkg_dir)
                    .map_err(|e| format!("Не удалось создать папку эффекта: {e}"))?;
                fs::write(pkg_dir.join("manifest.toml"), &manifest_str)
                    .map_err(|e| format!("Ошибка записи manifest.toml: {e}"))?;
                fs::write(pkg_dir.join("shader.wgsl"), &wgsl_source)
                    .map_err(|e| format!("Ошибка записи shader.wgsl: {e}"))?;

                Ok(InstalledEffect {
                    manifest,
                    wgsl_source,
                })
            })();

            let _ = tx.send(StoreEvent::PackageInstalled {
                id,
                result: Box::new(result),
            });
            ctx.request_repaint();
        });
    }

    pub fn uninstall_package(&mut self, id: &str) {
        let pkg_dir = effects_dir().join(id);
        let _ = fs::remove_dir_all(pkg_dir);
        self.installed.remove(id);
    }

    pub fn poll(&mut self) {
        while let Ok(ev) = self.rx.try_recv() {
            match ev {
                StoreEvent::CatalogLoaded(Ok(index)) => {
                    self.loading_catalog = false;
                    self.catalog = Some(index);
                }
                StoreEvent::CatalogLoaded(Err(err)) => {
                    self.loading_catalog = false;
                    self.status_message = Some(err);
                }
                StoreEvent::PackageInstalled { id, result } => {
                    self.downloading_id = None;
                    match *result {
                        Ok(inst) => {
                            self.installed.insert(id, inst);
                        }
                        Err(err) => {
                            self.status_message = Some(err);
                        }
                    }
                }
            }
        }
    }

    pub fn installed_effects(&self) -> Vec<&InstalledEffect> {
        let mut list: Vec<_> = self
            .installed
            .values()
            .filter(|e| e.manifest.kind == EffectKind::Effect)
            .collect();
        list.sort_by(|a, b| a.manifest.name.cmp(&b.manifest.name));
        list
    }

    pub fn installed_transitions(&self) -> Vec<&InstalledEffect> {
        let mut list: Vec<_> = self
            .installed
            .values()
            .filter(|e| e.manifest.kind == EffectKind::Transition)
            .collect();
        list.sort_by(|a, b| a.manifest.name.cmp(&b.manifest.name));
        list
    }
}
