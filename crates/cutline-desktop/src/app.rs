use std::path::PathBuf;

use cutline_core::Project;
use eframe::egui::{self, Align, Layout, RichText, Stroke};

use crate::projects_view::{ProjectsAction, ProjectsView};
use crate::theme::{
    apply_theme, setup_fonts, BG_CANVAS, BORDER_SUBTLE, SURFACE_PANEL, TEXT_PRIMARY, TEXT_SECONDARY,
};

enum AppScreen {
    Projects,
    Editor { project: Box<Project>, path: PathBuf },
}

pub struct CutlineApp {
    screen: AppScreen,
    projects_view: ProjectsView,
}

impl CutlineApp {
    pub fn new(cc: &eframe::CreationContext<'_>) -> Self {
        apply_theme(&cc.egui_ctx);
        setup_fonts(&cc.egui_ctx);
        egui_extras::install_image_loaders(&cc.egui_ctx);

        Self {
            screen: AppScreen::Projects,
            projects_view: ProjectsView::new(),
        }
    }
}

impl eframe::App for CutlineApp {
    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        match &mut self.screen {
            AppScreen::Projects => {
                if let ProjectsAction::OpenProject { project, path } = self.projects_view.ui(ui) {
                    self.screen = AppScreen::Editor { project, path };
                }
            }
            AppScreen::Editor { project, path } => {
                let mut go_back = false;

                egui::Panel::top("editor_placeholder_topbar")
                    .exact_size(48.0)
                    .frame(
                        egui::Frame::new()
                            .fill(SURFACE_PANEL)
                            .stroke(Stroke::new(1.0, BORDER_SUBTLE))
                            .inner_margin(egui::Margin::symmetric(16, 8)),
                    )
                    .show(ui, |ui| {
                        ui.horizontal_centered(|ui| {
                            if ui.button("← Проекты").clicked() {
                                go_back = true;
                            }
                            ui.separator();
                            ui.label(
                                RichText::new(&project.meta.name)
                                    .strong()
                                    .color(TEXT_PRIMARY),
                            );
                            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                                ui.label(
                                    RichText::new(format!(
                                        "{}×{} · {} FPS",
                                        project.meta.resolution.width,
                                        project.meta.resolution.height,
                                        project.meta.fps
                                    ))
                                    .color(TEXT_SECONDARY),
                                );
                            });
                        });
                    });

                egui::CentralPanel::default()
                    .frame(egui::Frame::new().fill(BG_CANVAS))
                    .show(ui, |ui| {
                        ui.centered_and_justified(|ui| {
                            ui.label(
                                RichText::new(format!(
                                    "Проект открыт: {}",
                                    path.display()
                                ))
                                .color(TEXT_SECONDARY),
                            );
                        });
                    });

                if go_back {
                    self.projects_view.refresh();
                    self.screen = AppScreen::Projects;
                }
            }
        }
    }
}
