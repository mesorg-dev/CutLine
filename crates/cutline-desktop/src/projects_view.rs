use std::path::PathBuf;

use cutline_core::{
    core_version, create_project, Project, ProxyConfig, ProxyQuality, ProxyResolution, Resolution,
    ResolutionPreset,
};
use eframe::egui::{self, Align, Color32, CornerRadius, Layout, RichText, Stroke, Vec2};

use crate::storage::{
    default_project_path, delete_project_file, format_epoch_ms, list_projects_in_dir,
    load_project_from_path, projects_dir, save_project_to_path, StoredProjectEntry,
};
use crate::theme::{
    ACCENT, BG_CANVAS, BORDER_SUBTLE, DANGER, SURFACE_CARD, SURFACE_PANEL, SURFACE_RAISED,
    TEXT_PRIMARY, TEXT_SECONDARY,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ResolutionChoice {
    Vertical1080,
    Square1080,
    Landscape1080,
    Vertical720,
    Custom,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum FpsChoice {
    Fps24,
    Fps30,
    Fps60,
    Custom,
}

#[derive(Debug, Clone)]
pub struct NewProjectModal {
    pub open: bool,
    name: String,
    resolution_choice: ResolutionChoice,
    custom_width: u32,
    custom_height: u32,
    fps_choice: FpsChoice,
    custom_fps: u32,
    proxy: ProxyConfig,
    error: Option<String>,
}

impl Default for NewProjectModal {
    fn default() -> Self {
        Self {
            open: false,
            name: "Новый проект".to_string(),
            resolution_choice: ResolutionChoice::Vertical1080,
            custom_width: 1080,
            custom_height: 1920,
            fps_choice: FpsChoice::Fps30,
            custom_fps: 30,
            proxy: ProxyConfig::default(),
            error: None,
        }
    }
}

impl NewProjectModal {
    pub fn reset_and_open(&mut self) {
        *self = Self {
            open: true,
            ..Self::default()
        };
    }

    fn selected_resolution(&self) -> Resolution {
        match self.resolution_choice {
            ResolutionChoice::Vertical1080 => Resolution::from_preset(ResolutionPreset::Vertical1080),
            ResolutionChoice::Square1080 => Resolution::from_preset(ResolutionPreset::Square1080),
            ResolutionChoice::Landscape1080 => {
                Resolution::from_preset(ResolutionPreset::Landscape1080)
            }
            ResolutionChoice::Vertical720 => Resolution::from_preset(ResolutionPreset::Vertical720),
            ResolutionChoice::Custom => Resolution::new(self.custom_width, self.custom_height),
        }
    }

    fn selected_fps(&self) -> u32 {
        match self.fps_choice {
            FpsChoice::Fps24 => 24,
            FpsChoice::Fps30 => 30,
            FpsChoice::Fps60 => 60,
            FpsChoice::Custom => self.custom_fps,
        }
    }

    fn build_project(&self) -> Result<Project, String> {
        create_project(
            &self.name,
            self.selected_resolution(),
            self.selected_fps(),
            self.proxy,
        )
        .map_err(|e| e.to_string())
    }
}

pub enum ProjectsAction {
    None,
    OpenProject { project: Box<Project>, path: PathBuf },
}

pub struct ProjectsView {
    projects: Vec<StoredProjectEntry>,
    modal: NewProjectModal,
    status_error: Option<String>,
}

impl ProjectsView {
    pub fn new() -> Self {
        let mut view = Self {
            projects: Vec::new(),
            modal: NewProjectModal::default(),
            status_error: None,
        };
        view.refresh();
        view
    }

    pub fn refresh(&mut self) {
        self.projects = list_projects_in_dir(&projects_dir());
    }

    pub fn ui(&mut self, ui: &mut egui::Ui) -> ProjectsAction {
        let mut action = ProjectsAction::None;
        let ctx = ui.ctx().clone();

        egui::Panel::top("projects_topbar")
            .exact_size(56.0)
            .frame(
                egui::Frame::new()
                    .fill(SURFACE_PANEL)
                    .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                    .inner_margin(egui::Margin::symmetric(20, 10)),
            )
            .show(ui, |ui| {
                ui.horizontal_centered(|ui| {
                    ui.label(
                        RichText::new("Cutline")
                            .size(20.0)
                            .strong()
                            .color(TEXT_PRIMARY),
                    );
                    ui.label(
                        RichText::new(format!("core v{}", core_version()))
                            .size(12.0)
                            .color(TEXT_SECONDARY),
                    );

                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        let new_btn = egui::Button::new(
                            RichText::new("+ Новый проект")
                                .color(BG_CANVAS)
                                .strong(),
                        )
                        .fill(ACCENT)
                        .corner_radius(CornerRadius::same(6));

                        if ui.add(new_btn).clicked() {
                            self.modal.reset_and_open();
                        }

                        let open_btn = egui::Button::new(
                            RichText::new("Открыть .cutline.json").color(TEXT_PRIMARY),
                        )
                        .fill(SURFACE_RAISED)
                        .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                        .corner_radius(CornerRadius::same(6));

                        if ui.add(open_btn).clicked() {
                            if let Some(path) = rfd::FileDialog::new()
                                .add_filter("Cutline Project", &["json"])
                                .pick_file()
                            {
                                match load_project_from_path(&path) {
                                    Ok(project) => {
                                        self.status_error = None;
                                        action = ProjectsAction::OpenProject {
                                            project: Box::new(project),
                                            path,
                                        };
                                    }
                                    Err(err) => {
                                        self.status_error = Some(err);
                                    }
                                }
                            }
                        }
                    });
                });
            });

        egui::CentralPanel::default()
            .frame(
                egui::Frame::new()
                    .fill(BG_CANVAS)
                    .inner_margin(egui::Margin::same(24)),
            )
            .show(ui, |ui| {
                if let Some(err) = &self.status_error {
                    egui::Frame::new()
                        .fill(Color32::from_rgb(0x2A, 0x16, 0x18))
                        .stroke(Stroke::new(1.0, DANGER))
                        .corner_radius(CornerRadius::same(6))
                        .inner_margin(egui::Margin::symmetric(12, 8))
                        .show(ui, |ui| {
                            ui.label(RichText::new(err).color(TEXT_PRIMARY));
                        });
                    ui.add_space(12.0);
                }

                ui.horizontal(|ui| {
                    ui.label(
                        RichText::new("Проекты")
                            .size(18.0)
                            .strong()
                            .color(TEXT_PRIMARY),
                    );
                    ui.label(
                        RichText::new(format!("({})", self.projects.len()))
                            .size(14.0)
                            .color(TEXT_SECONDARY),
                    );
                });
                ui.add_space(12.0);

                if self.projects.is_empty() {
                    egui::Frame::new()
                        .fill(SURFACE_CARD)
                        .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                        .corner_radius(CornerRadius::same(8))
                        .inner_margin(egui::Margin::same(32))
                        .show(ui, |ui| {
                            ui.vertical_centered(|ui| {
                                ui.label(
                                    RichText::new("Нет сохранённых проектов")
                                        .size(16.0)
                                        .color(TEXT_PRIMARY),
                                );
                                ui.add_space(6.0);
                                ui.label(
                                    RichText::new("Создайте новый проект или откройте существующий .cutline.json")
                                        .size(13.0)
                                        .color(TEXT_SECONDARY),
                                );
                            });
                        });
                } else {
                    let mut to_delete: Option<PathBuf> = None;

                    egui::ScrollArea::vertical().show(ui, |ui| {
                        let card_width = 280.0_f32;
                        let spacing = 14.0_f32;
                        let avail = ui.available_width().max(card_width);
                        let cols = ((avail + spacing) / (card_width + spacing))
                            .floor()
                            .max(1.0) as usize;

                        for row in self.projects.chunks(cols) {
                            ui.horizontal(|ui| {
                                for entry in row {
                                    if let Some(card_act) =
                                        Self::project_card(ui, entry, card_width)
                                    {
                                        match card_act {
                                            CardAction::Open => {
                                                action = ProjectsAction::OpenProject {
                                                    project: Box::new(entry.project.clone()),
                                                    path: entry.path.clone(),
                                                };
                                            }
                                            CardAction::Delete => {
                                                to_delete = Some(entry.path.clone());
                                            }
                                        }
                                    }
                                    ui.add_space(spacing - 8.0);
                                }
                            });
                            ui.add_space(spacing - 8.0);
                        }
                    });

                    if let Some(del_path) = to_delete {
                        match delete_project_file(&del_path) {
                            Ok(()) => {
                                self.status_error = None;
                                self.refresh();
                            }
                            Err(err) => {
                                self.status_error = Some(err);
                            }
                        }
                    }
                }
            });

        if self.modal.open {
            if let Some((project, path)) = self.show_new_project_modal(&ctx) {
                action = ProjectsAction::OpenProject {
                    project: Box::new(project),
                    path,
                };
            }
        }

        action
    }

    fn project_card(
        ui: &mut egui::Ui,
        entry: &StoredProjectEntry,
        width: f32,
    ) -> Option<CardAction> {
        let mut result = None;
        let meta = &entry.project.meta;

        let proxy_text = if meta.proxy.enabled {
            let res = match meta.proxy.resolution_preset {
                ProxyResolution::P360 => "360p",
                ProxyResolution::P540 => "540p",
                ProxyResolution::P720 => "720p",
            };
            let qual = match meta.proxy.quality {
                ProxyQuality::Low => "Low",
                ProxyQuality::Medium => "Medium",
                ProxyQuality::High => "High",
            };
            format!("Прокси: {res} · {qual}")
        } else {
            "Прокси: Выкл".to_string()
        };

        egui::Frame::new()
            .fill(SURFACE_CARD)
            .stroke(Stroke::new(1.0, BORDER_SUBTLE))
            .corner_radius(CornerRadius::same(8))
            .inner_margin(egui::Margin::same(14))
            .show(ui, |ui| {
                ui.set_width(width - 28.0);
                ui.set_min_height(126.0);

                ui.label(
                    RichText::new(&meta.name)
                        .size(16.0)
                        .strong()
                        .color(TEXT_PRIMARY),
                );
                ui.add_space(4.0);
                ui.label(
                    RichText::new(format!(
                        "{}×{} · {} FPS",
                        meta.resolution.width, meta.resolution.height, meta.fps
                    ))
                    .size(13.0)
                    .color(TEXT_SECONDARY),
                );
                ui.label(RichText::new(proxy_text).size(12.0).color(TEXT_SECONDARY));
                ui.label(
                    RichText::new(format!("Обновлён: {}", format_epoch_ms(meta.updated_at_ms)))
                        .size(12.0)
                        .color(TEXT_SECONDARY),
                );

                ui.add_space(10.0);
                ui.horizontal(|ui| {
                    let open_btn = egui::Button::new(
                        RichText::new("Открыть").color(BG_CANVAS).strong(),
                    )
                    .fill(ACCENT)
                    .corner_radius(CornerRadius::same(5));
                    if ui.add(open_btn).clicked() {
                        result = Some(CardAction::Open);
                    }

                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        let del_btn =
                            egui::Button::new(RichText::new("Удалить").color(DANGER))
                                .fill(SURFACE_RAISED)
                                .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                                .corner_radius(CornerRadius::same(5));
                        if ui.add(del_btn).clicked() {
                            result = Some(CardAction::Delete);
                        }
                    });
                });
            });

        result
    }

    fn show_new_project_modal(&mut self, ctx: &egui::Context) -> Option<(Project, PathBuf)> {
        let mut created: Option<(Project, PathBuf)> = None;
        let mut open = self.modal.open;

        egui::Window::new("Новый проект")
            .open(&mut open)
            .collapsible(false)
            .resizable(false)
            .anchor(egui::Align2::CENTER_CENTER, Vec2::ZERO)
            .fixed_size(Vec2::new(440.0, 420.0))
            .show(ctx, |ui| {
                ui.label(RichText::new("Название проекта").color(TEXT_SECONDARY));
                ui.add(
                    egui::TextEdit::singleline(&mut self.modal.name)
                        .desired_width(f32::INFINITY),
                );
                ui.add_space(8.0);

                ui.label(RichText::new("Разрешение").color(TEXT_SECONDARY));
                ui.horizontal_wrapped(|ui| {
                    ui.selectable_value(
                        &mut self.modal.resolution_choice,
                        ResolutionChoice::Vertical1080,
                        "9:16 (1080×1920)",
                    );
                    ui.selectable_value(
                        &mut self.modal.resolution_choice,
                        ResolutionChoice::Square1080,
                        "1:1 (1080×1080)",
                    );
                    ui.selectable_value(
                        &mut self.modal.resolution_choice,
                        ResolutionChoice::Landscape1080,
                        "16:9 (1920×1080)",
                    );
                    ui.selectable_value(
                        &mut self.modal.resolution_choice,
                        ResolutionChoice::Vertical720,
                        "720p (720×1280)",
                    );
                    ui.selectable_value(
                        &mut self.modal.resolution_choice,
                        ResolutionChoice::Custom,
                        "Своё",
                    );
                });

                if self.modal.resolution_choice == ResolutionChoice::Custom {
                    ui.horizontal(|ui| {
                        ui.label("Ш:");
                        ui.add(egui::DragValue::new(&mut self.modal.custom_width).range(256..=4096));
                        ui.label("В:");
                        ui.add(egui::DragValue::new(&mut self.modal.custom_height).range(256..=4096));
                    });
                }
                ui.add_space(8.0);

                ui.label(RichText::new("Частота кадров (FPS)").color(TEXT_SECONDARY));
                ui.horizontal(|ui| {
                    ui.selectable_value(&mut self.modal.fps_choice, FpsChoice::Fps24, "24");
                    ui.selectable_value(&mut self.modal.fps_choice, FpsChoice::Fps30, "30");
                    ui.selectable_value(&mut self.modal.fps_choice, FpsChoice::Fps60, "60");
                    ui.selectable_value(&mut self.modal.fps_choice, FpsChoice::Custom, "Свой");
                    if self.modal.fps_choice == FpsChoice::Custom {
                        ui.add(egui::DragValue::new(&mut self.modal.custom_fps).range(15..=120));
                    }
                });
                ui.add_space(8.0);

                ui.label(RichText::new("Прокси-файлы").color(TEXT_SECONDARY));
                ui.checkbox(&mut self.modal.proxy.enabled, "Включить прокси для монтажа");
                if self.modal.proxy.enabled {
                    ui.horizontal(|ui| {
                        ui.label("Размер:");
                        ui.selectable_value(
                            &mut self.modal.proxy.resolution_preset,
                            ProxyResolution::P360,
                            "360p",
                        );
                        ui.selectable_value(
                            &mut self.modal.proxy.resolution_preset,
                            ProxyResolution::P540,
                            "540p",
                        );
                        ui.selectable_value(
                            &mut self.modal.proxy.resolution_preset,
                            ProxyResolution::P720,
                            "720p",
                        );
                    });
                    ui.horizontal(|ui| {
                        ui.label("Качество:");
                        ui.selectable_value(
                            &mut self.modal.proxy.quality,
                            ProxyQuality::Low,
                            "Low",
                        );
                        ui.selectable_value(
                            &mut self.modal.proxy.quality,
                            ProxyQuality::Medium,
                            "Medium",
                        );
                        ui.selectable_value(
                            &mut self.modal.proxy.quality,
                            ProxyQuality::High,
                            "High",
                        );
                    });
                }

                if let Some(err) = &self.modal.error {
                    ui.add_space(6.0);
                    ui.label(RichText::new(err).color(DANGER));
                }

                ui.add_space(14.0);
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    let create_btn = egui::Button::new(
                        RichText::new("Создать").color(BG_CANVAS).strong(),
                    )
                    .fill(ACCENT)
                    .corner_radius(CornerRadius::same(6));

                    if ui.add(create_btn).clicked() {
                        match self.modal.build_project() {
                            Ok(project) => {
                                let path = default_project_path(&project);
                                match save_project_to_path(&project, &path) {
                                    Ok(()) => {
                                        self.modal.error = None;
                                        self.modal.open = false;
                                        self.refresh();
                                        created = Some((project, path));
                                    }
                                    Err(err) => {
                                        self.modal.error = Some(err);
                                    }
                                }
                            }
                            Err(err) => {
                                self.modal.error = Some(err);
                            }
                        }
                    }

                    if ui.button("Отмена").clicked() {
                        self.modal.open = false;
                    }
                });
            });

        if !open {
            self.modal.open = false;
        }
        created
    }
}

enum CardAction {
    Open,
    Delete,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_project_modal_builds_valid_default_project() {
        let modal = NewProjectModal::default();
        let project = modal.build_project().expect("default modal should be valid");
        assert_eq!(project.meta.resolution, Resolution::new(1080, 1920));
        assert_eq!(project.meta.fps, 30);
        assert!(project.meta.proxy.enabled);
    }

    #[test]
    fn new_project_modal_rejects_odd_custom_dimensions() {
        let modal = NewProjectModal {
            resolution_choice: ResolutionChoice::Custom,
            custom_width: 1081,
            ..Default::default()
        };
        assert!(modal.build_project().is_err());
    }
}
