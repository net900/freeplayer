use std::{fs::File, io::Read, path::Path};

use egui::{pos2, Color32, FontId, Rect, Ui};

const MAX_SRT_BYTES: usize = 2 * 1024 * 1024;

pub(crate) struct Captions {
    cues: Vec<Cue>,
    max_span: f64,
}

struct Cue {
    start: f64,
    end: f64,
    text: String,
}

impl Captions {
    pub(crate) fn sidecar(video: &Path) -> Option<Self> {
        let mut bytes = Vec::new();
        File::open(video.with_extension("srt"))
            .ok()?
            .take((MAX_SRT_BYTES + 1) as u64)
            .read_to_end(&mut bytes)
            .ok()?;
        if bytes.len() > MAX_SRT_BYTES {
            return None;
        }
        let text = std::str::from_utf8(&bytes).ok()?;
        let captions = Self::parse(text);
        (!captions.cues.is_empty()).then_some(captions)
    }

    pub(crate) fn has_cues(&self) -> bool {
        !self.cues.is_empty()
    }

    fn parse(text: &str) -> Self {
        let mut cues = Vec::new();
        let mut lines = text.trim_start_matches('\u{feff}').lines().peekable();
        while let Some(line) = lines.next() {
            let Some((start, end)) = line.split_once("-->") else {
                continue;
            };
            let (Some(start), Some(end)) = (
                timestamp(start.trim()),
                end.split_whitespace().next().and_then(timestamp),
            ) else {
                continue;
            };
            let mut text = String::new();
            while let Some(line) = lines.next_if(|line| !line.trim().is_empty()) {
                if !text.is_empty() {
                    text.push('\n');
                }
                text.push_str(line.trim());
            }
            if end > start && !text.is_empty() {
                cues.push(Cue { start, end, text });
            }
        }
        cues.sort_by(|a, b| a.start.total_cmp(&b.start));
        let max_span = cues
            .iter()
            .map(|cue| cue.end - cue.start)
            .fold(0.0, f64::max);
        Self { cues, max_span }
    }

    fn at(&self, seconds: f64) -> Option<&str> {
        let stop = self.cues.partition_point(|cue| cue.start <= seconds);
        let start = self.cues[..stop].partition_point(|cue| cue.start < seconds - self.max_span);
        self.cues[start..stop]
            .iter()
            .rev()
            .find(|cue| seconds < cue.end)
            .map(|cue| cue.text.as_str())
    }

    pub(crate) fn paint(&self, ui: &Ui, picture: Rect, bottom: f32, seconds: f64) {
        let Some(text) = self.at(seconds) else { return };
        let width = (picture.width() * 0.84).min(760.0);
        let wrap = (width - 24.0).max(1.0);
        let font = FontId::proportional((picture.height() * 0.037).clamp(15.0, 32.0));
        let color = Color32::WHITE;
        let mut job = egui::text::LayoutJob::simple(text.to_owned(), font, color, wrap);
        job.halign = egui::Align::Center;
        let painter = ui.painter().with_clip_rect(picture);
        let galley = painter.layout_job(job);
        let bottom = bottom.min(picture.bottom() - 14.0);
        let anchor = pos2(picture.center().x, bottom - galley.size().y - 6.0);
        let rect = Rect::from_center_size(
            pos2(anchor.x, anchor.y + galley.size().y * 0.5),
            galley.size() + egui::vec2(24.0, 12.0),
        );
        painter.rect_filled(rect, 6.0, Color32::from_black_alpha(198));
        painter.galley(anchor, galley, color);
    }
}

fn timestamp(value: &str) -> Option<f64> {
    let (hours, rest) = value.split_once(':')?;
    let (minutes, rest) = rest.split_once(':')?;
    let (seconds, millis) = rest.split_once(',').or_else(|| rest.split_once('.'))?;
    if millis.len() != 3 {
        return None;
    }
    let (hours, minutes, seconds, millis) = (
        hours.parse::<u32>().ok()?,
        minutes.parse::<u32>().ok()?,
        seconds.parse::<u32>().ok()?,
        millis.parse::<u32>().ok()?,
    );
    (minutes < 60 && seconds < 60 && millis < 1000)
        .then_some(hours as f64 * 3600.0 + (minutes * 60 + seconds) as f64 + millis as f64 / 1000.0)
}

pub(crate) fn preview_position(track: Rect, x: f32, duration: f64) -> f64 {
    let fraction = ((x - track.left()) / track.width().max(1.0)).clamp(0.0, 1.0);
    f64::from(fraction) * duration
}

pub(crate) fn paint_time(ui: &Ui, track: Rect, x: f32, text: String) {
    let painter = ui.painter();
    let color = Color32::WHITE;
    let galley = painter.layout_no_wrap(text, FontId::proportional(13.0), color);
    let size = galley.size() + egui::vec2(18.0, 8.0);
    let half = (size.x * 0.5).min(track.width() * 0.5);
    let rect = Rect::from_center_size(
        pos2(
            x.clamp(track.left() + half, track.right() - half),
            track.top() - 5.0 - size.y * 0.5,
        ),
        size,
    );
    painter.rect_filled(rect, 7.0, Color32::from_black_alpha(226));
    painter.galley(rect.center() - galley.size() * 0.5, galley, color);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn captions_follow_seek_and_handle_overlaps() {
        let captions = Captions::parse("\u{feff}1\r\n00:00:01,000 --> 00:00:04,000\r\n第一句\r\nsecond line\r\n \r\n2\r\n00:00:02.500 --> 00:00:03.500\r\n另一句\r\n");
        assert_eq!(captions.at(0.5), None);
        assert_eq!(captions.at(2.5), Some("另一句"));
        assert_eq!(captions.at(3.5), Some("第一句\nsecond line"));
        assert_eq!(captions.at(4.0), None);
        assert_eq!(captions.at(1.0), Some("第一句\nsecond line"));
    }

    #[test]
    fn scrub_clamps_beyond_both_ends() {
        let track = Rect::from_min_max(pos2(40.0, 0.0), pos2(140.0, 24.0));
        assert_eq!(preview_position(track, 5.0, 120.0), 0.0);
        assert_eq!(preview_position(track, 90.0, 120.0), 60.0);
        assert_eq!(preview_position(track, 160.0, 120.0), 120.0);
    }
}
