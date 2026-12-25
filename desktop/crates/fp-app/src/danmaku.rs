use fp_protocol::DanmakuLine;
use std::collections::HashMap;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    Scroll,
    Top,
    Bottom,
}

#[derive(Clone, Debug)]
pub struct Bullet {
    pub time: f64,
    pub text: String,
    pub color: String,
    pub mode: Mode,
    pub width: f32,
}

impl Bullet {
    fn from_line(line: &DanmakuLine) -> Option<Self> {
        let text = line.text.trim().to_string();
        if text.is_empty() {
            return None;
        }
        let mode = match line.mode.trim().to_ascii_lowercase().as_str() {
            "top" | "5" => Mode::Top,
            "bottom" | "4" => Mode::Bottom,
            _ => Mode::Scroll,
        };
        Some(Self {
            time: line.time.max(0.0),
            text,
            color: line.color.clone(),
            mode,
            width: 0.0,
        })
    }
}

#[derive(Clone, Debug)]
pub struct ActiveBullet {
    pub index: usize,
    pub lane: usize,
    pub fixed: bool,
    #[allow(dead_code)]
    pub bottom: bool,
    pub x: f32,
    pub y: f32,
    pub start: f64,
    pub width: f32,
}

#[derive(Clone, Debug)]
struct Tail {
    at: f64,
    width: f32,
    used: bool,
}

impl Default for Tail {
    fn default() -> Self {
        Self {
            at: 0.0,
            width: 0.0,
            used: false,
        }
    }
}

/// Style and geometry for one frame. Widths are measured lazily on the UI
/// thread only when a bullet is about to spawn.
pub struct Config<'a> {
    pub viewport_w: f32,
    pub lane_height: f32,
    pub top: f32,
    pub max_rows: usize,
    pub speed: f32,
    pub rate: f64,
    pub dedupe: bool,
    pub block_words: &'a [String],
}

const CATCH_UP: f64 = 1.0;
const SEEK_JUMP: f64 = 2.0;
const MAX_LANES: usize = 24;

pub struct Track {
    bullets: Vec<Bullet>,
    cursor: usize,
    active: Vec<ActiveBullet>,
    tails: Vec<Tail>,
    top_free: Vec<f64>,
    bottom_free: Vec<f64>,
    last_text: HashMap<String, f64>,
    last_pos: Option<f64>,
    flight: f64,
    fixed_dur: f64,
    lanes: usize,
}

impl Default for Track {
    fn default() -> Self {
        Self {
            bullets: Vec::new(),
            cursor: 0,
            active: Vec::new(),
            tails: Vec::new(),
            top_free: Vec::new(),
            bottom_free: Vec::new(),
            last_text: HashMap::new(),
            last_pos: None,
            flight: 0.0,
            fixed_dur: 0.0,
            lanes: 0,
        }
    }
}

impl Track {
    pub fn set_lines(&mut self, lines: &[DanmakuLine]) {
        self.bullets = lines.iter().filter_map(Bullet::from_line).collect();
        self.bullets.sort_by(|a, b| {
            a.time
                .partial_cmp(&b.time)
                .unwrap_or(std::cmp::Ordering::Equal)
        });
        self.reset_layout();
    }

    /// Drops on-screen state while keeping parsed lines and measured widths.
    pub fn reset_playback(&mut self) {
        self.reset_layout();
    }

    pub fn is_empty(&self) -> bool {
        self.bullets.is_empty()
    }

    pub fn bullet(&self, index: usize) -> &Bullet {
        &self.bullets[index]
    }

    #[allow(dead_code)]
    pub fn active(&self) -> &[ActiveBullet] {
        &self.active
    }

    fn reset_layout(&mut self) {
        self.cursor = 0;
        self.active.clear();
        self.tails.clear();
        self.top_free.clear();
        self.bottom_free.clear();
        self.last_text.clear();
        self.last_pos = None;
        self.lanes = 0;
        self.flight = 0.0;
        self.fixed_dur = 0.0;
    }

    fn lower_bound(&self, time: f64) -> usize {
        let mut low = 0usize;
        let mut high = self.bullets.len();
        while low < high {
            let mid = (low + high) / 2;
            if self.bullets[mid].time < time {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        low
    }

    pub fn tick<F: FnMut(&str) -> f32>(
        &mut self,
        pos: f64,
        cfg: &Config<'_>,
        mut measure: F,
    ) -> &[ActiveBullet] {
        if self.bullets.is_empty() {
            self.active.clear();
            return &self.active;
        }
        let pos = pos.max(0.0);
        let flight = (8.0 * cfg.rate / cfg.speed.clamp(0.5, 2.5) as f64).clamp(1.0, 60.0);
        let fixed_dur = 4.0 * cfg.rate;
        let lanes = cfg.max_rows.clamp(1, MAX_LANES);
        let mut seeked = false;
        if self.lanes == 0 {
            self.flight = flight;
            self.fixed_dur = fixed_dur;
            self.lanes = lanes;
            self.tails = vec![Tail::default(); lanes];
            self.top_free = vec![f64::NEG_INFINITY; lanes];
            self.bottom_free = vec![f64::NEG_INFINITY; lanes];
        }

        // Detect seeks before applying style/geometry rescaling. Visible
        // bullets keep their progress; spawns skip forward to the target so a
        // seek never floods the screen with stale lines.
        if let Some(last) = self.last_pos {
            let delta = pos - last;
            if pos < last - 0.05 || delta > SEEK_JUMP {
                for bullet in &mut self.active {
                    bullet.start += delta;
                }
                self.active.retain(|b| {
                    let life = if b.fixed { self.fixed_dur } else { self.flight };
                    let elapsed = pos - b.start;
                    elapsed >= -0.1 && elapsed <= life
                });
                self.cursor = self.lower_bound(pos - 1e-6);
                self.last_text.clear();
                seeked = true;
            }
        } else {
            self.cursor = self.lower_bound(pos - 1e-6);
        }

        if (self.flight - flight).abs() > 1e-4
            || (self.fixed_dur - fixed_dur).abs() > 1e-4
            || self.lanes != lanes
        {
            self.rescale(pos, flight, fixed_dur, lanes);
        } else if seeked {
            self.rebuild_tails(pos);
        }

        while self.cursor < self.bullets.len() && self.bullets[self.cursor].time <= pos {
            let index = self.cursor;
            self.cursor += 1;
            let time = self.bullets[index].time;
            if pos - time > CATCH_UP {
                continue;
            }
            if blocked(&self.bullets[index].text, cfg.block_words) {
                continue;
            }
            if cfg.dedupe {
                if let Some(&previous) = self.last_text.get(&self.bullets[index].text) {
                    if time - previous < self.flight {
                        continue;
                    }
                }
                self.last_text
                    .insert(self.bullets[index].text.clone(), time);
            }
            let width = if self.bullets[index].width > 0.0 {
                self.bullets[index].width
            } else {
                let measured = measure(&self.bullets[index].text).max(1.0);
                self.bullets[index].width = measured;
                measured
            };
            let mode = self.bullets[index].mode;
            let gap = (cfg.lane_height * 0.6).max(4.0);
            let lane = match mode {
                Mode::Scroll => self.find_scroll_lane(time, width, cfg.viewport_w, flight, gap),
                Mode::Top | Mode::Bottom => {
                    let bottom = mode == Mode::Bottom;
                    self.find_fixed_lane(bottom, time)
                }
            };
            let Some(lane) = lane else {
                continue;
            };
            match mode {
                Mode::Scroll => {
                    self.tails[lane] = Tail {
                        at: time,
                        width,
                        used: true,
                    };
                }
                Mode::Top => self.top_free[lane] = time + fixed_dur,
                Mode::Bottom => self.bottom_free[lane] = time + fixed_dur,
            }
            let y = cfg.top + lane as f32 * cfg.lane_height + cfg.lane_height * 0.5;
            self.active.push(ActiveBullet {
                index,
                lane,
                fixed: mode != Mode::Scroll,
                bottom: mode == Mode::Bottom,
                x: 0.0,
                y,
                start: time,
                width,
            });
        }

        let flight_now = self.flight;
        let fixed_now = self.fixed_dur;
        let viewport_w = cfg.viewport_w.max(1.0);
        self.active.retain(|b| {
            let life = if b.fixed { fixed_now } else { flight_now };
            let elapsed = pos - b.start;
            elapsed >= -0.1 && elapsed <= life
        });
        for bullet in &mut self.active {
            bullet.y = cfg.top + bullet.lane as f32 * cfg.lane_height + cfg.lane_height * 0.5;
            if bullet.fixed {
                bullet.x = (viewport_w - bullet.width) / 2.0;
            } else {
                let progress = ((pos - bullet.start) / flight_now).clamp(0.0, 1.0) as f32;
                bullet.x = viewport_w - progress * (viewport_w + bullet.width);
            }
        }
        self.last_pos = Some(pos);
        &self.active
    }

    fn rescale(&mut self, pos: f64, new_flight: f64, new_fixed: f64, new_lanes: usize) {
        let old_flight = self.flight.max(1e-6);
        let old_fixed = self.fixed_dur.max(1e-6);
        self.active.retain_mut(|bullet| {
            if bullet.lane >= new_lanes {
                return false;
            }
            let old_life = if bullet.fixed { old_fixed } else { old_flight };
            let new_life = if bullet.fixed { new_fixed } else { new_flight };
            let progress = (pos - bullet.start) / old_life;
            if progress < -0.1 || progress > 1.0 {
                return false;
            }
            bullet.start = pos - progress.clamp(0.0, 1.0) * new_life;
            true
        });
        self.flight = new_flight;
        self.fixed_dur = new_fixed;
        self.lanes = new_lanes;
        self.tails = vec![Tail::default(); new_lanes];
        self.top_free = vec![f64::NEG_INFINITY; new_lanes];
        self.bottom_free = vec![f64::NEG_INFINITY; new_lanes];
        self.rebuild_tails(pos);
    }

    fn rebuild_tails(&mut self, pos: f64) {
        let lanes = self.lanes;
        for lane in 0..lanes {
            if let Some(bullet) = self
                .active
                .iter()
                .filter(|b| b.lane == lane && !b.fixed)
                .max_by(|a, b| {
                    a.start
                        .partial_cmp(&b.start)
                        .unwrap_or(std::cmp::Ordering::Equal)
                })
            {
                self.tails[lane] = Tail {
                    at: bullet.start,
                    width: bullet.width,
                    used: true,
                };
            }
            let fixed_until = self
                .active
                .iter()
                .filter(|b| b.lane == lane && b.fixed)
                .map(|b| b.start + self.fixed_dur)
                .fold(f64::NEG_INFINITY, f64::max);
            if self.top_free[lane] < fixed_until {
                self.top_free[lane] = fixed_until;
            }
            if self.bottom_free[lane] < fixed_until {
                self.bottom_free[lane] = fixed_until;
            }
        }
        let _ = pos;
    }

    fn find_scroll_lane(
        &self,
        time: f64,
        width: f32,
        viewport_w: f32,
        flight: f64,
        gap: f32,
    ) -> Option<usize> {
        for (lane, tail) in self.tails.iter().enumerate().take(self.lanes) {
            if !tail.used || keeps_clear(tail, time, width, viewport_w, flight, gap) {
                return Some(lane);
            }
        }
        None
    }

    fn find_fixed_lane(&self, bottom: bool, time: f64) -> Option<usize> {
        for offset in 0..self.lanes {
            let lane = if bottom {
                self.lanes - 1 - offset
            } else {
                offset
            };
            let free_at = if bottom {
                self.bottom_free[lane]
            } else {
                self.top_free[lane]
            };
            if free_at <= time {
                return Some(lane);
            }
        }
        None
    }
}

fn blocked(text: &str, words: &[String]) -> bool {
    if words.is_empty() {
        return false;
    }
    let lower = text.to_lowercase();
    words
        .iter()
        .any(|word| !word.is_empty() && lower.contains(word.as_str()))
}

/// A lane stays clear while the previous bullet's tail has a gap from the
/// right edge and a faster (wider) newcomer cannot catch it before it exits.
fn keeps_clear(tail: &Tail, at: f64, width: f32, viewport_w: f32, flight: f64, gap: f32) -> bool {
    if !tail.used {
        return true;
    }
    let dt = at - tail.at;
    if dt < 0.0 {
        return false;
    }
    let screen = viewport_w as f64;
    let tail_width = tail.width as f64;
    let new_width = width as f64;
    let gap = gap as f64;
    let v0 = (screen + tail_width) / flight;
    let v = (screen + new_width) / flight;
    if dt * v0 < tail_width + gap {
        return false;
    }
    if v > v0 && (flight - dt) * v > screen - gap {
        return false;
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    fn line(time: f64, text: &str, mode: &str) -> DanmakuLine {
        DanmakuLine {
            id: format!("{time}"),
            time,
            text: text.to_string(),
            color: "#FFFFFF".to_string(),
            mode: mode.to_string(),
            like_count: 0,
            liked: false,
            user_name: String::new(),
        }
    }

    fn config<'a>(width: f32, rows: usize, block: &'a [String]) -> Config<'a> {
        Config {
            viewport_w: width,
            lane_height: 30.0,
            top: 10.0,
            max_rows: rows,
            speed: 1.0,
            rate: 1.0,
            dedupe: false,
            block_words: block,
        }
    }

    #[test]
    fn lanes_never_overlap_and_scroll_moves_left() {
        let mut track = Track::default();
        let lines: Vec<_> = (0..20)
            .map(|i| line(i as f64 * 0.1, &format!("line {i}"), "scroll"))
            .collect();
        track.set_lines(&lines);
        let cfg = config(1000.0, 4, &[]);
        let mut first_x = HashMap::new();
        for step in 0..200 {
            let pos = step as f64 * 0.05;
            let active = track.tick(pos, &cfg, |text| text.len() as f32 * 10.0);
            let mut by_lane: HashMap<usize, Vec<(f32, f32)>> = HashMap::new();
            for bullet in active {
                by_lane
                    .entry(bullet.lane)
                    .or_default()
                    .push((bullet.x, bullet.width));
                if let Some(&x) = first_x.get(&bullet.index) {
                    assert!(bullet.x < x, "bullet {} must move left", bullet.index);
                } else {
                    first_x.insert(bullet.index, bullet.x);
                }
            }
            for (_, mut spans) in by_lane {
                spans.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap_or(std::cmp::Ordering::Equal));
                for pair in spans.windows(2) {
                    assert!(
                        pair[0].0 + pair[0].1 <= pair[1].0 + 1.0,
                        "lane overlap: {:?} vs {:?}",
                        pair[0],
                        pair[1]
                    );
                }
            }
            assert!(active.len() <= 140);
        }
    }

    #[test]
    fn fixed_top_and_bottom_dwell_then_expire() {
        let mut track = Track::default();
        track.set_lines(&[line(0.0, "top", "top"), line(0.0, "bottom", "bottom")]);
        let cfg = config(1000.0, 4, &[]);
        let active = track.tick(0.0, &cfg, |_| 50.0);
        assert_eq!(active.len(), 2);
        assert!(active.iter().any(|b| b.fixed && !b.bottom && b.lane == 0));
        assert!(active.iter().any(|b| b.fixed && b.bottom && b.lane == 3));
        for t in [1.0, 2.0, 3.0, 3.9] {
            assert_eq!(track.tick(t, &cfg, |_| 50.0).len(), 2);
        }
        let active = track.tick(4.1, &cfg, |_| 50.0);
        assert!(active.is_empty());
    }

    #[test]
    fn seek_carries_visible_bullets_without_jump_or_flood() {
        let mut track = Track::default();
        track.set_lines(&[
            line(0.0, "first", "scroll"),
            line(1.0, "second", "scroll"),
            line(5.0, "skipped", "scroll"),
            line(10.0, "after seek", "scroll"),
        ]);
        let cfg = config(1000.0, 4, &[]);
        track.tick(0.0, &cfg, |_| 100.0);
        let before = track
            .tick(1.0, &cfg, |_| 100.0)
            .iter()
            .find(|b| b.index == 0)
            .map(|b| b.x)
            .unwrap();
        let after = track
            .tick(10.0, &cfg, |_| 100.0)
            .iter()
            .find(|b| b.index == 0)
            .map(|b| b.x)
            .unwrap();
        assert!(
            (before - after).abs() < 0.01,
            "seek must not teleport {before} -> {after}"
        );
        assert!(
            track.active().iter().all(|b| b.index != 2),
            "skipped seek bullets are not replayed"
        );
        assert!(
            track.active().iter().any(|b| b.index == 3),
            "new bullets spawn from the target"
        );
    }

    #[test]
    fn speed_compensation_keeps_wall_clock_flight() {
        let mut track = Track::default();
        track.set_lines(&[line(0.0, "x", "scroll")]);
        let mut cfg = config(1000.0, 4, &[]);
        cfg.rate = 2.0;
        // At 2x the same 8s wall crossing spans 16s of media time.
        let start_x = track.tick(0.0, &cfg, |_| 100.0)[0].x;
        let mut mid_x = start_x;
        for t in 1..=15 {
            let active = track.tick(t as f64, &cfg, |_| 100.0);
            assert!(!active.is_empty());
            if t == 8 {
                mid_x = active[0].x;
            }
        }
        assert!(start_x > mid_x);
        assert!(!track.tick(15.9, &cfg, |_| 100.0).is_empty());
        assert!(track.tick(16.1, &cfg, |_| 100.0).is_empty());
    }

    #[test]
    fn block_words_dedupe_and_stale_catchup() {
        let mut track = Track::default();
        track.set_lines(&[
            line(0.0, "广告", "scroll"),
            line(0.0, "same", "scroll"),
            line(0.1, "same", "scroll"),
            line(0.2, "fresh", "scroll"),
        ]);
        let words = vec!["广告".to_string()];
        let mut cfg = config(1000.0, 4, &words);
        cfg.dedupe = true;
        track.tick(0.0, &cfg, |_| 50.0);
        let active = track.tick(0.25, &cfg, |_| 50.0);
        assert_eq!(active.len(), 2, "blocked and duplicate lines are skipped");
        // A frame that jumped 1.5s (under the 2s seek threshold) skips stale bullets.
        let mut track = Track::default();
        track.set_lines(&[line(0.0, "first", "scroll"), line(0.4, "stale", "scroll")]);
        let cfg = config(1000.0, 4, &[]);
        track.tick(0.0, &cfg, |_| 50.0);
        let active = track.tick(1.5, &cfg, |_| 50.0);
        assert!(
            active.iter().all(|b| b.index != 1),
            "1.1s stale bullet is skipped"
        );
        assert!(
            active.iter().any(|b| b.index == 0),
            "already visible bullet stays"
        );
    }
}
