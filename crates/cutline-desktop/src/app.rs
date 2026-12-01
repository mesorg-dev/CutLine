use eframe::egui;
use eframe::egui_wgpu::RenderState;

use crate::editor_view::{EditorAction, EditorView};
use crate::projects_view::{ProjectsAction, ProjectsView};
use crate::theme::{apply_theme, setup_fonts};

enum AppScreen {
    Projects,
    Editor(Box<EditorView>),
}

pub struct CutlineApp {
    screen: AppScreen,
    projects_view: ProjectsView,
    wgpu_render_state: Option<RenderState>,
}

impl CutlineApp {
    pub fn new(cc: &eframe::CreationContext<'_>) -> Self {
        apply_theme(&cc.egui_ctx);
        setup_fonts(&cc.egui_ctx);
        egui_extras::install_image_loaders(&cc.egui_ctx);

        Self {
            screen: AppScreen::Projects,
            projects_view: ProjectsView::new(),
            wgpu_render_state: cc.wgpu_render_state.clone(),
        }
    }
}

impl eframe::App for CutlineApp {
    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        match &mut self.screen {
            AppScreen::Projects => {
                if let ProjectsAction::OpenProject { project, path } = self.projects_view.ui(ui) {
                    self.screen = AppScreen::Editor(Box::new(EditorView::new(
                        *project,
                        path,
                        ctx,
                        self.wgpu_render_state.clone(),
                    )));
                }
            }
            AppScreen::Editor(editor) => {
                if let EditorAction::BackToProjects = editor.ui(ui) {
                    self.projects_view.refresh();
                    self.screen = AppScreen::Projects;
                }
            }
        }
    }
}
