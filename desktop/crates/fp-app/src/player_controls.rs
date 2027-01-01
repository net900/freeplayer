use crate::{design, Episode};
use egui::{pos2, vec2, Align2, Color32, Rect, Ui};

pub fn includes_current(episodes: &[Episode], current: &str) -> bool {
    episodes.len() > 1
        && !current.is_empty()
        && episodes.iter().any(|episode| episode.id == current)
}

pub fn adjacent<'a>(
    episodes: &'a [Episode],
    current: &str,
    next: &str,
    forward: bool,
) -> Option<&'a Episode> {
    let index = episodes.iter().position(|e| e.id == current);
    if forward {
        if !next.is_empty() && next != current {
            if let Some(e) = episodes.iter().find(|e| e.id == next) {
                return Some(e);
            }
        }
        episodes.get(index? + 1)
    } else {
        episodes.get(index?.checked_sub(1)?)
    }
}

#[derive(Default)]
pub struct Wheel {
    last: Option<f64>,
    pending: f32,
}
impl Wheel {
    pub fn step(&mut self, input: &egui::InputState, enabled: bool) -> Option<bool> {
        if !enabled || input.pointer.any_down() {
            self.pending = 0.;
            return None;
        }
        let mut delta = 0.;
        for event in &input.events {
            if let egui::Event::MouseWheel {
                delta: d,
                modifiers,
                unit,
                ..
            } = event
            {
                if !modifiers.is_none() || d.y.abs() <= d.x.abs() {
                    continue;
                }
                delta += match unit {
                    egui::MouseWheelUnit::Point => d.y,
                    _ => d.y * 40.,
                };
            }
        }
        if delta == 0. {
            return None;
        }
        let elapsed = self.last.map_or(f64::INFINITY, |t| input.time - t);
        if elapsed < 0.30 {
            return None;
        }
        if self.pending.signum() != delta.signum() {
            self.pending = 0.;
        }
        self.pending += delta;
        if self.pending.abs() < 12. {
            return None;
        }
        self.pending = 0.;
        self.last = Some(input.time);
        Some(delta < 0.)
    }
}

const RATES: [f64; 9] = [0.5, 0.75, 1., 1.25, 1.5, 2., 2.5, 3., 5.];
const ROW: f32 = 32.;
fn speed_rect(body: Rect, button: Rect) -> Rect {
    let w = 144.;
    let h = ROW * RATES.len() as f32 + 12.;
    let x = (button.center().x - w * 0.5).clamp(
        body.left() + 8.,
        (body.right() - w - 8.).max(body.left() + 8.),
    );
    let y = (design::seek_target(body, true).top() - h - 8.).max(body.top() + 4.);
    Rect::from_min_size(pos2(x, y), vec2(w, h))
}

pub fn speed_popup(ui: &mut Ui, body: Rect, button: Rect, speed: f64) -> (Option<f64>, bool) {
    let rect = speed_rect(body, button);
    let paint = ui.painter().with_clip_rect(rect);
    paint.rect(
        rect,
        10.,
        Color32::from_rgb(26, 29, 34),
        (1., design::BORDER),
        egui::StrokeKind::Inside,
    );
    let mut chosen = None;
    for (i, rate) in RATES.into_iter().enumerate() {
        let row = Rect::from_min_size(
            rect.min + vec2(6., 6. + i as f32 * ROW),
            vec2(rect.width() - 12., ROW),
        );
        let response = ui
            .interact(
                row,
                egui::Id::unique(("speed-row", i)),
                egui::Sense::click(),
            )
            .on_hover_cursor(egui::CursorIcon::PointingHand);
        let active = (rate - speed).abs() < 0.001;
        let label = format!("{rate}×");
        response
            .widget_info(|| egui::WidgetInfo::selected(egui::Role::Button, true, active, &label));
        if response.hovered() || response.has_focus() || active {
            paint.rect_filled(
                row.shrink(1.),
                6.,
                Color32::from_white_alpha(if response.hovered() { 30 } else { 16 }),
            );
        }
        if response.has_focus() {
            design::paint_focus_ring(&paint, row.shrink(1.), 6.);
        }
        paint.text(
            row.left_center() + vec2(10., 0.),
            Align2::LEFT_CENTER,
            label,
            egui::FontId::proportional(13.),
            if active { design::ACCENT } else { design::TEXT },
        );
        if active {
            paint.circle_filled(row.right_center() - vec2(13., 0.), 3., design::ACCENT);
        }
        if response.clicked() {
            chosen = Some(rate);
        }
    }
    let outside = ui.input(|i| {
        i.pointer.any_click()
            && i.pointer
                .interact_pos()
                .is_some_and(|p| !rect.contains(p) && !button.contains(p))
    });
    (chosen, outside)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SleepChoice {
    Cancel,
    AfterMinutes(u64),
}

const SLEEP_OPTIONS: [Option<u64>; 7] = [None, Some(15), Some(30), Some(45), Some(60), Some(90), Some(120)];

fn sleep_rect(body: Rect, button: Rect) -> Rect {
    let w = 176.;
    let h = ROW * SLEEP_OPTIONS.len() as f32 + 12.;
    let x = (button.center().x - w * 0.5).clamp(
        body.left() + 8.,
        (body.right() - w - 8.).max(body.left() + 8.),
    );
    let y = (design::seek_target(body, true).top() - h - 8.).max(body.top() + 4.);
    Rect::from_min_size(pos2(x, y), vec2(w, h))
}

/// Bottom-bar popup for the sleep timer. `remaining` is the current countdown
/// in seconds (if any) and `active_minutes` highlights the running preset.
pub fn sleep_popup(
    ui: &mut Ui,
    body: Rect,
    button: Rect,
    remaining: Option<u64>,
    active_minutes: Option<u64>,
) -> (Option<SleepChoice>, bool) {
    let rect = sleep_rect(body, button);
    let paint = ui.painter().with_clip_rect(rect);
    paint.rect(
        rect,
        10.,
        Color32::from_rgb(26, 29, 34),
        (1., design::BORDER),
        egui::StrokeKind::Inside,
    );
    let mut chosen = None;
    for (i, minutes) in SLEEP_OPTIONS.into_iter().enumerate() {
        let row = Rect::from_min_size(
            rect.min + vec2(6., 6. + i as f32 * ROW),
            vec2(rect.width() - 12., ROW),
        );
        let response = ui
            .interact(
                row,
                egui::Id::unique(("sleep-row", i)),
                egui::Sense::click(),
            )
            .on_hover_cursor(egui::CursorIcon::PointingHand);
        let active = match minutes {
            Some(value) => active_minutes == Some(value),
            None => remaining.is_none(),
        };
        let label = match minutes {
            None => "关闭定时".to_string(),
            Some(15) => "15 分钟后关闭".to_string(),
            Some(30) => "30 分钟后关闭".to_string(),
            Some(45) => "45 分钟后关闭".to_string(),
            Some(60) => "1 小时后关闭".to_string(),
            Some(90) => "1.5 小时后关闭".to_string(),
            Some(120) => "2 小时后关闭".to_string(),
            Some(value) => format!("{value} 分钟后关闭"),
        };
        response
            .widget_info(|| egui::WidgetInfo::selected(egui::Role::Button, true, active, &label));
        if response.hovered() || response.has_focus() || active {
            paint.rect_filled(
                row.shrink(1.),
                6.,
                Color32::from_white_alpha(if response.hovered() { 30 } else { 16 }),
            );
        }
        if response.has_focus() {
            design::paint_focus_ring(&paint, row.shrink(1.), 6.);
        }
        paint.text(
            row.left_center() + vec2(10., 0.),
            Align2::LEFT_CENTER,
            label,
            egui::FontId::proportional(13.),
            if active { design::ACCENT } else { design::TEXT },
        );
        if active {
            paint.circle_filled(row.right_center() - vec2(13., 0.), 3., design::ACCENT);
        }
        if response.clicked() {
            chosen = Some(match minutes {
                Some(value) => SleepChoice::AfterMinutes(value),
                None => SleepChoice::Cancel,
            });
        }
    }
    let outside = ui.input(|i| {
        i.pointer.any_click()
            && i.pointer
                .interact_pos()
                .is_some_and(|p| !rect.contains(p) && !button.contains(p))
    });
    (chosen, outside)
}

#[cfg(test)]
mod tests {
    use super::*;
    use egui::{
        Context, Event, Modifiers, MouseWheelSource, MouseWheelUnit, PointerButton, RawInput,
        TouchPhase,
    };
    fn episode(id: &str) -> Episode {
        Episode {
            id: id.into(),
            index: 1,
            title: String::new(),
            duration_sec: 0,
            extra: Default::default(),
        }
    }
    #[test]
    fn liked_episode_list_must_match_the_playing_episode() {
        let items = [episode("a"), episode("b"), episode("c")];
        assert!(!includes_current(&items, "not-in-this-series"));
        assert!(!includes_current(&items[..1], "a"));
        assert!(includes_current(&items, "b"));
        assert_eq!(adjacent(&items, "b", "", false).unwrap().id, "a");
        assert_eq!(adjacent(&items, "b", "", true).unwrap().id, "c");
    }
    #[test]
    fn adjacent_falls_back_and_respects_edges() {
        let list = [episode("a"), episode("b"), episode("c")];
        let get = |id: &str, next: &str, fwd| adjacent(&list, id, next, fwd).map(|e| e.id.as_str());
        assert_eq!(get("a", "", true), Some("b"));
        assert_eq!(get("a", "invalid", true), Some("b"));
        assert_eq!(get("b", "b", true), Some("c"));
        assert_eq!(get("a", "c", true), Some("c"));
        assert_eq!(get("b", "", false), Some("a"));
        assert_eq!(get("c", "", true), None);
        assert_eq!(get("a", "", false), None);
        assert_eq!(get("unknown", "", true), None);
    }
    #[test]
    fn wheel_input_direction_cooldown_and_modal_priority() {
        let ctx = Context::default();
        let mut wheel = Wheel::default();
        let mut step = |time: f64, x: f32, y: f32, enabled: bool| {
            let mut got = None;
            let mut out = ctx.run_ui(
                RawInput {
                    time: Some(time),
                    events: vec![
                        Event::PointerMoved(pos2(300., 200.)),
                        Event::MouseWheel {
                            unit: MouseWheelUnit::Line,
                            delta: vec2(x, y),
                            modifiers: Modifiers::NONE,
                            phase: TouchPhase::Move,
                            source: MouseWheelSource::Wheel,
                        },
                    ],
                    ..Default::default()
                },
                |ui| {
                    got = ui.input(|i| wheel.step(i, enabled));
                },
            );
            out.textures_delta.clear();
            got
        };
        assert_eq!(step(0., 0., -1., true), Some(true));
        assert_eq!(step(0.05, 0., -1., true), None);
        assert_eq!(step(0.4, 0., 1., true), Some(false));
        assert_eq!(step(0.8, 0., -1., false), None);
        assert_eq!(step(1.2, 2., 0., true), None);
        assert_eq!(step(1.6, 0., -1., true), Some(true));
    }
    #[test]
    fn speed_popup_clicks_every_row_and_blocks_video() {
        for (w, h) in [(960., 540.), (1440., 810.), (1920., 1080.)] {
            let body = Rect::from_min_max(pos2(0., 36.), pos2(w, h));
            let btn = Rect::from_center_size(pos2(w - 190., h - 32.), vec2(44., 34.));
            let menu = speed_rect(body, btn);
            assert!(body.contains_rect(menu));
            assert!(menu.bottom() < design::seek_target(body, true).top());
            for (i, rate) in RATES.into_iter().enumerate() {
                let ctx = Context::default();
                let mut hits = Vec::new();
                let pos = pos2(menu.center().x, menu.top() + 6. + (i as f32 + 0.5) * ROW);
                for step in 0..3 {
                    let mut events = vec![Event::PointerMoved(pos)];
                    if step != 0 {
                        events.push(Event::PointerButton {
                            pos,
                            button: PointerButton::Primary,
                            pressed: step == 1,
                            modifiers: Modifiers::NONE,
                        });
                    }
                    let mut out = ctx.run_ui(
                        RawInput {
                            screen_rect: Some(body),
                            events,
                            ..Default::default()
                        },
                        |ui| {
                            let video = ui.interact(
                                body,
                                egui::Id::unique("test-video"),
                                egui::Sense::click(),
                            );
                            let (choice, outside) = speed_popup(ui, body, btn, 1.);
                            assert!(!video.clicked() && !outside);
                            if let Some(v) = choice {
                                hits.push(v);
                            }
                        },
                    );
                    out.textures_delta.clear();
                }
                assert_eq!(hits, vec![rate], "width={w} row={i}");
            }
        }
    }
}
