use eframe::egui::{self, Color32, CornerRadius, FontData, FontDefinitions, FontFamily, Stroke};

pub const BG_CANVAS: Color32 = Color32::from_rgb(0x09, 0x09, 0x0B);
pub const SURFACE_PANEL: Color32 = Color32::from_rgb(0x12, 0x12, 0x16);
pub const SURFACE_CARD: Color32 = Color32::from_rgb(0x1A, 0x1A, 0x20);
pub const SURFACE_RAISED: Color32 = Color32::from_rgb(0x24, 0x24, 0x2C);
pub const BORDER_SUBTLE: Color32 = Color32::from_rgb(0x2A, 0x2A, 0x33);
pub const ACCENT: Color32 = Color32::from_rgb(0xF4, 0xF4, 0xF7);
pub const TEXT_PRIMARY: Color32 = Color32::from_rgb(0xF4, 0xF4, 0xF7);
pub const TEXT_SECONDARY: Color32 = Color32::from_rgb(0x94, 0x94, 0xA3);
pub const DANGER: Color32 = Color32::from_rgb(0xE0, 0x52, 0x52);

/// Configures dark monochrome visuals matching Cutline's aesthetic.
pub fn apply_theme(ctx: &egui::Context) {
    let mut visuals = egui::Visuals::dark();

    visuals.window_fill = SURFACE_PANEL;
    visuals.panel_fill = SURFACE_PANEL;
    visuals.faint_bg_color = SURFACE_CARD;
    visuals.extreme_bg_color = BG_CANVAS;
    visuals.code_bg_color = SURFACE_RAISED;

    visuals.window_stroke = Stroke::new(1.0, BORDER_SUBTLE);
    visuals.window_corner_radius = CornerRadius::same(8);

    visuals.widgets.noninteractive.bg_fill = SURFACE_CARD;
    visuals.widgets.noninteractive.weak_bg_fill = SURFACE_CARD;
    visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0, BORDER_SUBTLE);
    visuals.widgets.noninteractive.fg_stroke = Stroke::new(1.0, TEXT_PRIMARY);
    visuals.widgets.noninteractive.corner_radius = CornerRadius::same(6);

    visuals.widgets.inactive.bg_fill = SURFACE_RAISED;
    visuals.widgets.inactive.weak_bg_fill = SURFACE_CARD;
    visuals.widgets.inactive.bg_stroke = Stroke::new(1.0, BORDER_SUBTLE);
    visuals.widgets.inactive.fg_stroke = Stroke::new(1.0, TEXT_PRIMARY);
    visuals.widgets.inactive.corner_radius = CornerRadius::same(6);

    visuals.widgets.hovered.bg_fill = Color32::from_rgb(0x2E, 0x2E, 0x38);
    visuals.widgets.hovered.weak_bg_fill = SURFACE_RAISED;
    visuals.widgets.hovered.bg_stroke = Stroke::new(1.0, Color32::from_rgb(0x46, 0x46, 0x54));
    visuals.widgets.hovered.fg_stroke = Stroke::new(1.0, ACCENT);
    visuals.widgets.hovered.corner_radius = CornerRadius::same(6);

    visuals.widgets.active.bg_fill = Color32::from_rgb(0x38, 0x38, 0x44);
    visuals.widgets.active.weak_bg_fill = SURFACE_RAISED;
    visuals.widgets.active.bg_stroke = Stroke::new(1.0, ACCENT);
    visuals.widgets.active.fg_stroke = Stroke::new(1.0, ACCENT);
    visuals.widgets.active.corner_radius = CornerRadius::same(6);

    visuals.selection.bg_fill = Color32::from_rgb(0x3A, 0x3A, 0x48);
    visuals.selection.stroke = Stroke::new(1.0, ACCENT);

    visuals.override_text_color = Some(TEXT_PRIMARY);

    ctx.set_visuals(visuals);

    let mut style = (*ctx.style_of(egui::Theme::Dark)).clone();
    style.spacing.item_spacing = egui::vec2(8.0, 8.0);
    style.spacing.button_padding = egui::vec2(12.0, 6.0);
    ctx.set_style_of(egui::Theme::Dark, style);
}

/// Loads Windows Segoe UI for full Cyrillic support, keeping egui's built-in fonts as fallback.
pub fn setup_fonts(ctx: &egui::Context) {
    let mut fonts = FontDefinitions::default();

    let candidates = [
        r"C:\Windows\Fonts\segoeui.ttf",
        r"C:\Windows\Fonts\arial.ttf",
    ];

    for path in candidates {
        if let Ok(bytes) = std::fs::read(path) {
            fonts.font_data.insert(
                "system_cyrillic".to_owned(),
                FontData::from_owned(bytes).into(),
            );
            fonts
                .families
                .entry(FontFamily::Proportional)
                .or_default()
                .insert(0, "system_cyrillic".to_owned());
            break;
        }
    }

    ctx.set_fonts(fonts);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn palette_matches_cutline_spec() {
        assert_eq!(BG_CANVAS, Color32::from_rgb(0x09, 0x09, 0x0B));
        assert_eq!(SURFACE_PANEL, Color32::from_rgb(0x12, 0x12, 0x16));
        assert_eq!(SURFACE_CARD, Color32::from_rgb(0x1A, 0x1A, 0x20));
        assert_eq!(SURFACE_RAISED, Color32::from_rgb(0x24, 0x24, 0x2C));
        assert_eq!(BORDER_SUBTLE, Color32::from_rgb(0x2A, 0x2A, 0x33));
        assert_eq!(ACCENT, Color32::from_rgb(0xF4, 0xF4, 0xF7));
        assert_eq!(TEXT_PRIMARY, Color32::from_rgb(0xF4, 0xF4, 0xF7));
        assert_eq!(TEXT_SECONDARY, Color32::from_rgb(0x94, 0x94, 0xA3));
    }
}
