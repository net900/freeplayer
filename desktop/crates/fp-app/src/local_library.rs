use egui::{pos2, vec2, Align2, FontId, Rect, ScrollArea, Sense, Ui};

use crate::design::{self, Palette};

#[derive(Default)]
pub(crate) struct Filter {
    query: String,
    matches: Vec<usize>,
    valid: bool,
}

impl Filter {
    pub(crate) fn invalidate(&mut self) {
        self.valid = false;
    }

    pub(crate) fn update<'a>(
        &mut self,
        query: &str,
        entries: impl IntoIterator<Item = (&'a str, &'a str)>,
    ) -> bool {
        let query = query.trim();
        let changed = !self.valid || self.query != query;
        if changed {
            query.clone_into(&mut self.query);
            self.valid = true;
            self.matches.clear();
            if !query.is_empty() {
                let query = query.to_lowercase();
                self.matches
                    .extend(
                        entries
                            .into_iter()
                            .enumerate()
                            .filter_map(|(i, (title, folder))| {
                                (title.to_lowercase().contains(&query)
                                    || folder.to_lowercase().contains(&query))
                                .then_some(i)
                            }),
                    );
            }
        }
        changed
    }

    pub(crate) fn len(&self, total: usize) -> usize {
        if self.query.is_empty() {
            total
        } else {
            self.matches.len()
        }
    }

    pub(crate) fn index(&self, row: usize) -> usize {
        if self.query.is_empty() {
            row
        } else {
            self.matches[row]
        }
    }
}

pub(crate) fn progress(position: f64, duration: f64) -> f32 {
    if duration > 0.0 {
        (position / duration).clamp(0.0, 1.0) as f32
    } else {
        0.0
    }
}

const ROW_HEIGHT: f32 = 52.0;

pub(crate) fn list<R>(
    ui: &mut Ui,
    total: usize,
    reset_scroll: bool,
    rows: impl FnOnce(&mut Ui, std::ops::Range<usize>) -> R,
) -> R {
    let mut scroll = ScrollArea::vertical()
        .id_salt("local-library-list")
        .auto_shrink([false, false]);
    if reset_scroll {
        scroll = scroll.vertical_scroll_offset(0.0);
    }
    ui.scope(|ui| {
        ui.spacing_mut().item_spacing.y = 4.0;
        scroll.show_rows(ui, ROW_HEIGHT, total, rows).inner
    })
    .inner
}

pub(crate) fn line(ui: &Ui, text: &str, font: FontId, color: egui::Color32, rect: Rect) {
    let fitted = design::ellipsize_font(ui, text, font.clone(), rect.width().max(0.0));
    let mut job = egui::text::LayoutJob::simple(fitted, font, color, rect.width().max(0.0));
    job.break_on_newline = false;
    job.wrap.max_rows = 1;
    let painter = ui.painter();
    let galley = painter.layout_job(job);
    let pos = pos2(rect.left(), rect.center().y - galley.size().y * 0.5);
    painter.with_clip_rect(rect).galley(pos, galley, color);
}

pub(crate) fn section(ui: &mut Ui, title: &str, palette: Palette) {
    let (rect, _) = ui.allocate_exact_size(vec2(ui.available_width(), ROW_HEIGHT), Sense::hover());
    let painter = ui.painter();
    painter.text(
        pos2(rect.left() + 12.0, rect.center().y),
        Align2::LEFT_CENTER,
        title,
        design::display_font(design::SECTION_TITLE),
        palette.text,
    );
    painter.hline(rect.x_range(), rect.bottom() - 1.0, (1.0, palette.border));
}

pub(crate) fn row(
    ui: &mut Ui,
    path: &str,
    title: &str,
    subtitle: &str,
    progress: f32,
    resume: bool,
    palette: Palette,
) -> bool {
    let (_, rect) = ui.allocate_space(vec2(ui.available_width(), ROW_HEIGHT));
    let response = ui
        .interact(rect, ui.make_persistent_id((resume, path)), Sense::click())
        .on_hover_cursor(egui::CursorIcon::PointingHand);
    if !ui.is_rect_visible(rect) {
        return false;
    }
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, true, title));
    let painter = ui.painter();
    let active = response.hovered() || response.has_focus();
    let pressed = response.is_pointer_button_down_on();
    let radius = egui::CornerRadius::same(8);
    if active || pressed {
        let fill = if pressed {
            palette.border
        } else {
            palette.surface2
        };
        painter.rect_filled(rect, radius, fill);
    }
    if response.has_focus() {
        design::paint_focus_ring(painter, rect.shrink(4.0), 6.0);
    }

    let tint = if active || pressed {
        palette.accent
    } else {
        palette.text3
    };
    let badge = Rect::from_center_size(pos2(rect.left() + 28.0, rect.center().y), vec2(32.0, 32.0));
    painter.rect_filled(badge, egui::CornerRadius::same(7), palette.surface);
    painter.text(
        badge.center(),
        Align2::CENTER_CENTER,
        if resume {
            design::icon::HISTORY
        } else {
            design::icon::PLAY
        },
        design::icon_font(16.0),
        tint,
    );
    let left = badge.right() + 12.0;
    let right = (rect.right() - 96.0).max(left);
    let text_rect = |y| {
        Rect::from_min_max(
            pos2(left, rect.top() + y),
            pos2(right, rect.top() + y + 17.0),
        )
    };
    line(
        ui,
        title,
        FontId::proportional(14.0),
        palette.text,
        text_rect(6.0),
    );
    line(
        ui,
        subtitle,
        FontId::proportional(11.0),
        palette.text3,
        text_rect(24.0),
    );
    painter.text(
        pos2(rect.right() - 14.0, rect.center().y),
        Align2::RIGHT_CENTER,
        if resume { "继续播放" } else { "播放" },
        FontId::proportional(11.0),
        tint,
    );
    if progress > 0.001 && right > left {
        let track = Rect::from_min_size(pos2(left, rect.bottom() - 7.0), vec2(right - left, 2.0));
        painter.rect_filled(track, 1.0, palette.border);
        let mut fill = track;
        fill.set_width(track.width() * progress);
        painter.rect_filled(fill, 1.0, palette.accent);
    }
    response.clicked()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn filter_searches_both_columns_and_refreshes_after_rescan() {
        let mut filter = Filter::default();
        let entries = [("ÁLPHA", "Movies"), ("Demo", "TV/álpha"), ("Other", "TV")];
        assert!(filter.update("  ÁlPhA  ", entries));
        assert_eq!(filter.len(entries.len()), 2);
        assert_eq!([filter.index(0), filter.index(1)], [0, 1]);
        assert!(!filter.update("ÁlPhA", std::iter::empty()));
        filter.invalidate();
        assert!(filter.update("ÁlPhA", [("Other", "TV")]));
        assert_eq!(filter.len(1), 0);
        assert!(filter.update("", entries));
        assert_eq!(filter.len(entries.len()), 3);
        assert_eq!(filter.index(2), 2);
    }

    #[test]
    fn long_list_only_visits_visible_rows_and_scrolls() {
        let ctx = egui::Context::default();
        let mut visible = 0..0;
        for pass in 0..4 {
            let mut output = ctx.run_ui(
                egui::RawInput {
                    screen_rect: Some(Rect::from_min_size(pos2(0.0, 0.0), vec2(860.0, 280.0))),
                    events: if pass != 1 {
                        vec![]
                    } else {
                        vec![
                            egui::Event::PointerMoved(pos2(80.0, 80.0)),
                            egui::Event::MouseWheel {
                                unit: egui::MouseWheelUnit::Line,
                                delta: vec2(0.0, -40.0),
                                phase: egui::TouchPhase::Move,
                                source: egui::MouseWheelSource::Wheel,
                                modifiers: egui::Modifiers::NONE,
                            },
                        ]
                    },
                    ..Default::default()
                },
                |ui| {
                    egui::CentralPanel::default().show(ui, |ui| {
                        list(ui, 10_000, false, |ui, range| {
                            visible = range.clone();
                            for i in range {
                                let path = format!("video-{i}.mp4");
                                row(ui, &path, &path, "test", 0.2, false, design::DARK);
                            }
                        });
                    });
                },
            );
            output.textures_delta.clear();
            assert!(!visible.is_empty() && visible.len() < 12, "{visible:?}");
            if pass == 0 {
                assert_eq!(visible.start, 0);
            }
        }
        assert!(visible.start > 0, "{visible:?}");
    }
}
