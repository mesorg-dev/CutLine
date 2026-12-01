use std::collections::BTreeMap;

use cutline_core::{
    add_clip_effect, apply_speed_preset, clear_clip_transition_in, delete_keyframe,
    remove_clip_effect, reset_clip_transform, set_clip_effect_param, set_clip_reversed,
    set_clip_speed, set_clip_transform, set_clip_transition_in, toggle_clip_effect,
    upsert_keyframe, EasingCurve, Project, ProjectHistory, SpeedPreset, TimelineClip,
    KF_OFFSET_X, KF_OFFSET_Y, KF_OPACITY, KF_ROTATION, KF_SCALE, MAX_EDIT_CLIP_SPEED,
    MAX_TRANSFORM_OFFSET, MAX_TRANSFORM_OPACITY, MAX_TRANSFORM_ROTATION_DEG, MAX_TRANSFORM_SCALE,
    MIN_EDIT_CLIP_SPEED, MIN_TRANSFORM_OFFSET, MIN_TRANSFORM_OPACITY, MIN_TRANSFORM_ROTATION_DEG,
    MIN_TRANSFORM_SCALE, MIN_TRANSITION_DURATION_MS,
};
use eframe::egui::{self, RichText};

use crate::effects_store::EffectsStore;
use crate::theme::{ACCENT, DANGER, TEXT_PRIMARY, TEXT_SECONDARY};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum InspectorTab {
    Transform,
    Effects,
    Transition,
    Speed,
}

pub struct InspectorPane {
    tab: InspectorTab,
    selected_effect_to_add: Option<String>,
}

impl InspectorPane {
    pub fn new() -> Self {
        Self {
            tab: InspectorTab::Transform,
            selected_effect_to_add: None,
        }
    }

    pub fn ui(
        &mut self,
        ui: &mut egui::Ui,
        project: &mut Project,
        history: &mut ProjectHistory,
        selected_clip_id: Option<&str>,
        playhead_ms: u64,
        effects_store: &EffectsStore,
    ) {
        ui.label(
            RichText::new("Инспектор")
                .size(15.0)
                .strong()
                .color(TEXT_PRIMARY),
        );
        ui.add_space(6.0);

        let Some(clip_id) = selected_clip_id else {
            ui.label(
                RichText::new("Выберите клип на таймлайне для редактирования параметров.")
                    .color(TEXT_SECONDARY),
            );
            return;
        };

        let Some(clip) = find_clip(project, clip_id).cloned() else {
            ui.label(RichText::new("Клип не найден").color(TEXT_SECONDARY));
            return;
        };

        ui.horizontal_wrapped(|ui| {
            ui.selectable_value(&mut self.tab, InspectorTab::Transform, "Трансформ");
            ui.selectable_value(&mut self.tab, InspectorTab::Effects, "Эффекты");
            ui.selectable_value(&mut self.tab, InspectorTab::Transition, "Переход");
            ui.selectable_value(&mut self.tab, InspectorTab::Speed, "Скорость");
        });
        ui.separator();

        let local_ms = playhead_ms
            .saturating_sub(clip.timeline_start_ms)
            .min(clip.timeline_duration_ms());

        egui::ScrollArea::vertical().show(ui, |ui| match self.tab {
            InspectorTab::Transform => {
                self.transform_tab(ui, project, history, &clip, local_ms);
            }
            InspectorTab::Effects => {
                self.effects_tab(ui, project, history, &clip, effects_store);
            }
            InspectorTab::Transition => {
                self.transition_tab(ui, project, history, &clip, effects_store);
            }
            InspectorTab::Speed => {
                self.speed_tab(ui, project, history, &clip);
            }
        });
    }

    fn transform_tab(
        &self,
        ui: &mut egui::Ui,
        project: &mut Project,
        history: &mut ProjectHistory,
        clip: &TimelineClip,
        local_ms: u64,
    ) {
        let mut t = clip.transform;
        let mut changed = false;

        changed |= transform_row(
            ui,
            "Позиция X",
            &mut t.offset_x,
            MIN_TRANSFORM_OFFSET..=MAX_TRANSFORM_OFFSET,
            0.01,
            clip,
            KF_OFFSET_X,
            local_ms,
            project,
            history,
        );
        changed |= transform_row(
            ui,
            "Позиция Y",
            &mut t.offset_y,
            MIN_TRANSFORM_OFFSET..=MAX_TRANSFORM_OFFSET,
            0.01,
            clip,
            KF_OFFSET_Y,
            local_ms,
            project,
            history,
        );
        changed |= transform_row(
            ui,
            "Масштаб",
            &mut t.scale,
            MIN_TRANSFORM_SCALE..=MAX_TRANSFORM_SCALE,
            0.02,
            clip,
            KF_SCALE,
            local_ms,
            project,
            history,
        );
        changed |= transform_row(
            ui,
            "Поворот (°)",
            &mut t.rotation_deg,
            MIN_TRANSFORM_ROTATION_DEG..=MAX_TRANSFORM_ROTATION_DEG,
            1.0,
            clip,
            KF_ROTATION,
            local_ms,
            project,
            history,
        );
        changed |= transform_row(
            ui,
            "Прозрачность",
            &mut t.opacity,
            MIN_TRANSFORM_OPACITY..=MAX_TRANSFORM_OPACITY,
            0.01,
            clip,
            KF_OPACITY,
            local_ms,
            project,
            history,
        );

        if changed {
            history.push_snapshot(project.clone());
            let _ = set_clip_transform(project, &clip.id, t);
        }

        ui.add_space(10.0);
        if ui.button("Сбросить трансформ").clicked() {
            history.push_snapshot(project.clone());
            let _ = reset_clip_transform(project, &clip.id);
        }
    }

    fn effects_tab(
        &mut self,
        ui: &mut egui::Ui,
        project: &mut Project,
        history: &mut ProjectHistory,
        clip: &TimelineClip,
        effects_store: &EffectsStore,
    ) {
        let available = effects_store.installed_effects();
        if available.is_empty() {
            ui.label(
                RichText::new("Нет скачанных эффектов. Загрузите их в Магазине эффектов слева.")
                    .color(TEXT_SECONDARY),
            );
        } else {
            let current_id = self
                .selected_effect_to_add
                .clone()
                .unwrap_or_else(|| available[0].manifest.id.clone());
            let current_label = available
                .iter()
                .find(|e| e.manifest.id == current_id)
                .map(|e| e.manifest.name.as_str())
                .unwrap_or("Выбрать...");

            ui.horizontal(|ui| {
                egui::ComboBox::from_id_salt("add_effect_combo")
                    .selected_text(current_label)
                    .show_ui(ui, |ui| {
                        for eff in &available {
                            ui.selectable_value(
                                &mut self.selected_effect_to_add,
                                Some(eff.manifest.id.clone()),
                                &eff.manifest.name,
                            );
                        }
                    });

                if ui.button("+ Добавить").clicked() {
                    if let Some(eff) = available.iter().find(|e| e.manifest.id == current_id) {
                        let mut defaults = BTreeMap::new();
                        for p in &eff.manifest.params {
                            defaults.insert(p.key.clone(), p.default);
                        }
                        history.push_snapshot(project.clone());
                        let _ = add_clip_effect(project, &clip.id, &eff.manifest.id, defaults);
                    }
                }
            });
        }

        ui.add_space(8.0);
        for eff in &clip.effects {
            ui.group(|ui| {
                ui.horizontal(|ui| {
                    let mut enabled = eff.enabled;
                    if ui.checkbox(&mut enabled, &eff.effect_id).changed() {
                        history.push_snapshot(project.clone());
                        let _ = toggle_clip_effect(project, &clip.id, &eff.id);
                    }
                    if ui.small_button(RichText::new("Удалить").color(DANGER)).clicked() {
                        history.push_snapshot(project.clone());
                        let _ = remove_clip_effect(project, &clip.id, &eff.id);
                    }
                });

                if let Some(inst) = effects_store.installed.get(&eff.effect_id) {
                    for spec in &inst.manifest.params {
                        let mut val = eff.params.get(&spec.key).copied().unwrap_or(spec.default);
                        let resp = ui.add(
                            egui::Slider::new(&mut val, spec.min..=spec.max)
                                .text(&spec.label)
                                .step_by(spec.step as f64),
                        );
                        if resp.changed() {
                            if resp.drag_started() {
                                history.begin_gesture(project.clone());
                            }
                            history.ensure_gesture_committed();
                            let _ = set_clip_effect_param(
                                project,
                                &clip.id,
                                &eff.id,
                                &spec.key,
                                val,
                            );
                        }
                    }
                }
            });
            ui.add_space(4.0);
        }
    }

    fn transition_tab(
        &self,
        ui: &mut egui::Ui,
        project: &mut Project,
        history: &mut ProjectHistory,
        clip: &TimelineClip,
        effects_store: &EffectsStore,
    ) {
        let transitions = effects_store.installed_transitions();
        if let Some(tr) = &clip.transition_in {
            ui.label(
                RichText::new(format!("Активный переход: {}", tr.transition_id))
                    .strong()
                    .color(ACCENT),
            );
            let mut dur = tr.duration_ms as f32;
            let max_dur = clip.timeline_duration_ms().max(MIN_TRANSITION_DURATION_MS) as f32;
            if ui
                .add(
                    egui::Slider::new(&mut dur, MIN_TRANSITION_DURATION_MS as f32..=max_dur)
                        .text("Длительность (мс)"),
                )
                .changed()
            {
                history.push_snapshot(project.clone());
                let _ = set_clip_transition_in(
                    project,
                    &clip.id,
                    &tr.transition_id,
                    dur.round() as u64,
                    tr.params.clone(),
                );
            }

            if let Some(inst) = effects_store.installed.get(&tr.transition_id) {
                let mut params = tr.params.clone();
                let mut p_changed = false;
                for spec in &inst.manifest.params {
                    let mut val = params.get(&spec.key).copied().unwrap_or(spec.default);
                    if ui
                        .add(
                            egui::Slider::new(&mut val, spec.min..=spec.max)
                                .text(&spec.label)
                                .step_by(spec.step as f64),
                        )
                        .changed()
                    {
                        params.insert(spec.key.clone(), val);
                        p_changed = true;
                    }
                }
                if p_changed {
                    history.push_snapshot(project.clone());
                    let _ = set_clip_transition_in(
                        project,
                        &clip.id,
                        &tr.transition_id,
                        tr.duration_ms,
                        params,
                    );
                }
            }

            ui.add_space(6.0);
            if ui.button(RichText::new("Удалить переход").color(DANGER)).clicked() {
                history.push_snapshot(project.clone());
                let _ = clear_clip_transition_in(project, &clip.id);
            }
        } else {
            ui.label(RichText::new("Нет входящего перехода").color(TEXT_SECONDARY));
        }

        ui.separator();
        ui.label(RichText::new("Установить переход:").color(TEXT_SECONDARY));
        for tr in transitions {
            if ui.button(&tr.manifest.name).clicked() {
                let mut params = BTreeMap::new();
                for p in &tr.manifest.params {
                    params.insert(p.key.clone(), p.default);
                }
                history.push_snapshot(project.clone());
                let _ = set_clip_transition_in(
                    project,
                    &clip.id,
                    &tr.manifest.id,
                    MIN_TRANSITION_DURATION_MS.max(400),
                    params,
                );
            }
        }
    }

    fn speed_tab(
        &self,
        ui: &mut egui::Ui,
        project: &mut Project,
        history: &mut ProjectHistory,
        clip: &TimelineClip,
    ) {
        let mut speed = clip.speed;
        if ui
            .add(
                egui::Slider::new(&mut speed, MIN_EDIT_CLIP_SPEED..=MAX_EDIT_CLIP_SPEED)
                    .text("Скорость (x)")
                    .step_by(0.05),
            )
            .changed()
        {
            history.push_snapshot(project.clone());
            let _ = set_clip_speed(project, &clip.id, speed);
        }

        let mut rev = clip.reversed;
        if ui.checkbox(&mut rev, "Реверс воспроизведения").changed() {
            history.push_snapshot(project.clone());
            let _ = set_clip_reversed(project, &clip.id, rev);
        }

        ui.add_space(8.0);
        ui.label(RichText::new("Пресеты велосити (Speed Ramp):").color(TEXT_SECONDARY));
        ui.horizontal_wrapped(|ui| {
            let presets = [
                (SpeedPreset::Normal, "Normal (1x)"),
                (SpeedPreset::Montage, "Montage"),
                (SpeedPreset::Hero, "Hero"),
                (SpeedPreset::Bullet, "Bullet"),
                (SpeedPreset::FlashIn, "Flash In"),
                (SpeedPreset::FlashOut, "Flash Out"),
            ];
            for (preset, label) in presets {
                if ui.button(label).clicked() {
                    history.push_snapshot(project.clone());
                    let _ = apply_speed_preset(project, &clip.id, preset);
                }
            }
        });
    }
}

#[allow(clippy::too_many_arguments)]
fn transform_row(
    ui: &mut egui::Ui,
    label: &str,
    value: &mut f32,
    range: std::ops::RangeInclusive<f32>,
    speed: f32,
    clip: &TimelineClip,
    kf_prop: &str,
    local_ms: u64,
    project: &mut Project,
    history: &mut ProjectHistory,
) -> bool {
    let mut changed = false;
    let has_kf = clip
        .keyframes
        .iter()
        .find(|t| t.property == kf_prop)
        .is_some_and(|t| t.points.iter().any(|p| p.time_ms.abs_diff(local_ms) <= 20));

    ui.horizontal(|ui| {
        ui.label(RichText::new(label).color(TEXT_SECONDARY));
        if ui
            .add(egui::DragValue::new(value).range(range).speed(speed))
            .changed()
        {
            changed = true;
        }
        let kf_btn = ui.small_button(RichText::new("◆").color(if has_kf {
            ACCENT
        } else {
            TEXT_SECONDARY
        }));
        if kf_btn.clicked() {
            history.push_snapshot(project.clone());
            if has_kf {
                let _ = delete_keyframe(project, &clip.id, kf_prop, local_ms);
            } else {
                let _ = upsert_keyframe(
                    project,
                    &clip.id,
                    kf_prop,
                    local_ms,
                    *value,
                    EasingCurve::EaseInOut,
                );
            }
        }
    });
    changed
}

fn find_clip<'a>(project: &'a Project, clip_id: &str) -> Option<&'a TimelineClip> {
    project
        .tracks
        .iter()
        .flat_map(|t| t.clips.iter())
        .find(|c| c.id == clip_id)
}
