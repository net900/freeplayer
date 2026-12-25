//! Ownership and first-frame accounting for the gateway home feed.

use std::future::Future;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use fp_playback::NativePlayer;
use tokio::task::JoinHandle;

pub const FIRST_FRAME_TIMEOUT: Duration = Duration::from_secs(12);
const VISIBLE_HEAD_START: Duration = Duration::from_millis(650);

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Key {
    pub source: String,
    pub channel: String,
    pub item: String,
    pub quality: String,
}

/// Each load owns fresh evidence. A callback queued before reassignment can
/// neither publish into the new load nor use its player after invalidation.
#[derive(Default)]
pub struct FrameProof {
    invalid: AtomicBool,
    uploaded: AtomicBool,
}

impl FrameProof {
    pub fn valid(&self) -> bool {
        !self.invalid.load(Ordering::Acquire)
    }

    pub fn uploaded(&self) -> bool {
        self.valid() && self.uploaded.load(Ordering::Acquire)
    }

    pub fn mark_uploaded(&self) {
        if self.valid() {
            self.uploaded.store(true, Ordering::Release);
        }
    }

    pub fn clear_upload(&self) {
        self.uploaded.store(false, Ordering::Release);
    }

    fn invalidate(&self) {
        self.invalid.store(true, Ordering::Release);
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Phase {
    Resolving,
    Opening,
    Held,
    Failed,
}

pub struct Load {
    pub id: u64,
    pub key: Key,
    pub phase: Phase,
    pub proof: Arc<FrameProof>,
    pub retries: u8,
    pub media: Option<(String, String)>,
    pub task: Option<JoinHandle<()>>,
}

impl Load {
    pub fn new(id: u64, key: Key) -> Self {
        Self {
            id,
            key,
            phase: Phase::Resolving,
            proof: Arc::new(FrameProof::default()),
            retries: 0,
            media: None,
            task: None,
        }
    }

    pub fn fail(&mut self) {
        self.cancel();
        self.phase = Phase::Failed;
    }

    fn cancel(&mut self) {
        self.proof.invalidate();
        if let Some(task) = self.task.take() {
            task.abort();
        }
    }
}

impl Drop for Load {
    fn drop(&mut self) {
        self.cancel();
    }
}

#[derive(Default)]
pub struct Slot {
    pub player: Option<Arc<Mutex<NativePlayer>>>,
    pub texture: Option<egui::TextureId>,
    pub load: Option<Load>,
}

impl Slot {
    pub fn matches(&self, key: &Key) -> bool {
        self.load.as_ref().is_some_and(|load| &load.key == key)
    }

    /// Zero-allocation form of [`Slot::matches`] for the per-frame UI path.
    pub fn matches_parts(&self, source: &str, channel: &str, item: &str, quality: &str) -> bool {
        self.load.as_ref().is_some_and(|load| {
            load.key.source == source
                && load.key.channel == channel
                && load.key.item == item
                && load.key.quality == quality
        })
    }

    pub fn accepts(&self, id: u64, key: &Key) -> bool {
        self.load
            .as_ref()
            .is_some_and(|load| load.id == id && &load.key == key && load.phase == Phase::Resolving)
    }

    pub fn uploaded(&self) -> bool {
        self.load.as_ref().is_some_and(|load| load.proof.uploaded())
    }

    pub fn pending_frame(&self) -> bool {
        self.load.as_ref().is_some_and(|load| {
            load.phase == Phase::Resolving
                || (load.phase == Phase::Opening && !load.proof.uploaded())
        })
    }

    pub fn clear(&mut self) {
        if let Some(load) = self.load.take() {
            drop(load);
            if let Some(player) = &self.player {
                if let Ok(player) = player.lock() {
                    let _ = player.stop();
                }
            }
        }
    }
}

/// Upload callbacks are independent of the visible texture mesh. Resizing
/// invalidates its pixels, even when the registered texture ID stays the same.
pub fn queue_upload(ui: &egui::Ui, rect: egui::Rect, slot: &Slot, size: (i32, i32), visible: bool) {
    let (Some(load), Some(player), Some(_)) = (&slot.load, &slot.player, slot.texture) else {
        return;
    };
    if !needs_upload(load.phase, visible, load.proof.uploaded()) {
        return;
    }
    if let Ok(player) = player.lock() {
        if player.set_output_size(size.0, size.1) {
            load.proof.clear_upload();
        }
    }
    let proof = load.proof.clone();
    let player = player.clone();
    let ctx = ui.ctx().clone();
    ui.painter().add(egui::PaintCallback {
        rect,
        callback: Arc::new(egui_glow::CallbackFn::new(move |_, _| {
            if !proof.valid() {
                return;
            }
            if let Ok(player) = player.lock() {
                if proof.valid() && player.render() {
                    let first = !proof.uploaded();
                    proof.mark_uploaded();
                    if first {
                        ctx.request_repaint();
                    }
                }
            }
        })),
    });
}

pub fn allow_standby(presented: bool, visible_for: Duration, full_cache_busy: bool) -> bool {
    !full_cache_busy && (presented || visible_for >= VISIBLE_HEAD_START)
}

pub fn needs_upload(phase: Phase, visible: bool, uploaded: bool) -> bool {
    phase == Phase::Opening && (visible || !uploaded) || phase == Phase::Held && visible
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Outcome {
    Painted,
    Superseded,
    Timeout,
    Failed,
}

impl Outcome {
    pub fn label(self) -> &'static str {
        match self {
            Self::Painted => "painted",
            Self::Superseded => "superseded",
            Self::Timeout => "timeout",
            Self::Failed => "failed",
        }
    }
}

pub struct Selection {
    pub id: u64,
    pub key: Key,
    pub started: Instant,
    pub initial: bool,
    pub bench: bool,
    pub preloaded: bool,
    pub painted: Arc<OnceLock<Instant>>,
    pub reported: bool,
    pub dwell_started: bool,
    pub warm_started: bool,
}

impl Selection {
    pub fn new(
        id: u64,
        key: Key,
        started: Instant,
        initial: bool,
        bench: bool,
        preloaded: bool,
    ) -> Self {
        Self {
            id,
            key,
            started,
            initial,
            bench,
            preloaded,
            painted: Arc::default(),
            reported: false,
            dwell_started: false,
            warm_started: false,
        }
    }

    pub fn finish(&mut self, otherwise: Outcome) -> Option<(Outcome, Option<u128>)> {
        if self.reported {
            return None;
        }
        let elapsed = self
            .painted
            .get()
            .map(|painted| painted.saturating_duration_since(self.started).as_millis());
        let outcome = if elapsed.is_some() {
            Outcome::Painted
        } else {
            otherwise
        };
        self.reported = true;
        Some((outcome, elapsed))
    }
}

#[derive(Default)]
pub struct Bench {
    pub attempted: usize,
    pub painted: Vec<u128>,
    pub preloaded: usize,
    pub superseded: usize,
    pub timed_out: usize,
    pub failed: usize,
    pub no_op: usize,
}

impl Bench {
    pub fn summary(&mut self) -> String {
        self.painted.sort_unstable();
        let p95 = self.painted.len().saturating_mul(95).div_ceil(100);
        let p95 = p95.checked_sub(1).and_then(|index| self.painted.get(index));
        format!(
            "bench summary attempted={} painted={} preloaded={} superseded={} timeout={} failed={} no_op={} p95_ms={p95:?}",
            self.attempted, self.painted.len(), self.preloaded, self.superseded,
            self.timed_out, self.failed, self.no_op,
        )
    }
}

/// Wakes the single cache worker even if it is waiting for HTTP or a permit.
#[derive(Default)]
pub struct Cancel {
    cancelled: AtomicBool,
    wake: tokio::sync::Notify,
}

impl Cancel {
    pub fn stop(&self) {
        self.cancelled.store(true, Ordering::Release);
        self.wake.notify_one();
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Acquire)
    }

    pub async fn run<T>(&self, work: impl Future<Output = T>) -> Option<T> {
        if self.is_cancelled() {
            return None;
        }
        tokio::select! {
            biased;
            _ = self.wake.notified() => None,
            result = work => Some(result),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn key(item: &str) -> Key {
        Key {
            source: "test".into(),
            channel: "home".into(),
            item: item.into(),
            quality: "720p".into(),
        }
    }

    #[test]
    fn late_reply_and_old_upload_cannot_win_after_a_b_a() {
        let mut slot = Slot {
            load: Some(Load::new(1, key("a"))),
            ..Slot::default()
        };
        let old = slot.load.as_ref().unwrap().proof.clone();
        old.mark_uploaded();
        slot.load = Some(Load::new(2, key("b")));
        slot.load = Some(Load::new(3, key("a")));
        old.mark_uploaded();
        assert!(!old.uploaded());
        assert!(!slot.uploaded());
        assert!(!slot.accepts(1, &key("a")));
        assert!(slot.accepts(3, &key("a")));
        let mut other = key("a");
        other.source = "other".into();
        assert!(!slot.accepts(3, &other));
    }

    #[test]
    fn matches_parts_matches_the_full_key() {
        let mut slot = Slot {
            load: Some(Load::new(1, key("a"))),
            ..Slot::default()
        };
        let full = key("a");
        assert!(slot.matches_parts(&full.source, &full.channel, &full.item, &full.quality));
        assert!(!slot.matches_parts("test", "home", "b", "720p"));
        assert!(!slot.matches_parts("other", "home", "a", "720p"));
        assert!(!slot.matches_parts("test", "home", "a", "1080p"));
        slot.load = None;
        assert!(!slot.matches_parts("test", "home", "a", "720p"));
    }

    #[test]
    fn promotion_moves_request_and_media_together() {
        let mut current = Slot::default();
        let mut next = Slot::default();
        let mut load = Load::new(1, key("b"));
        load.media = Some(("episode-b".into(), "stream-b".into()));
        next.load = Some(load);
        std::mem::swap(&mut current, &mut next);
        assert!(current.accepts(1, &key("b")));
        assert_eq!(current.load.unwrap().media.as_ref().unwrap().0, "episode-b");
    }

    #[test]
    fn standby_can_upload_while_current_resolves_and_stops_after_first_frame() {
        assert!(!needs_upload(Phase::Resolving, true, false));
        assert!(needs_upload(Phase::Opening, false, false));
        assert!(!needs_upload(Phase::Opening, false, true));
        assert!(!needs_upload(Phase::Held, false, true));
        assert!(!allow_standby(false, Duration::from_millis(200), false));
        assert!(allow_standby(false, Duration::from_secs(1), false));
        assert!(!allow_standby(true, Duration::from_secs(5), true));
    }

    #[test]
    fn only_a_matching_submission_counts_and_it_is_reported_once() {
        let started = Instant::now();
        let mut old = Selection::new(1, key("a"), started, false, true, false);
        let old_callback = old.painted.clone();
        assert_eq!(
            old.finish(Outcome::Superseded),
            Some((Outcome::Superseded, None))
        );
        let mut current = Selection::new(2, key("a"), started, false, true, false);
        old_callback
            .set(started + Duration::from_millis(1))
            .unwrap();
        assert!(current.painted.get().is_none());
        current
            .painted
            .set(started + Duration::from_millis(40))
            .unwrap();
        assert_eq!(
            current.finish(Outcome::Timeout),
            Some((Outcome::Painted, Some(40)))
        );
        assert_eq!(current.finish(Outcome::Timeout), None);
    }

    #[test]
    fn bench_includes_swipes_without_a_frame() {
        let mut bench = Bench {
            attempted: 4,
            painted: vec![13],
            superseded: 1,
            timed_out: 1,
            no_op: 1,
            ..Bench::default()
        };
        let summary = bench.summary();
        assert!(summary.contains("attempted=4 painted=1"));
        assert!(summary.contains("superseded=1 timeout=1 failed=0 no_op=1"));
        assert!(summary.contains("p95_ms=Some(13)"));
        assert!(Bench::default().summary().contains("p95_ms=None"));
    }

    #[tokio::test]
    async fn cancellation_releases_a_permit_during_a_stalled_read() {
        let gate = tokio::sync::Semaphore::new(1);
        let cancel = Cancel::default();
        let (started, wait) = tokio::sync::oneshot::channel();
        let work = cancel.run(async {
            let _permit = gate.acquire().await.unwrap();
            started.send(()).unwrap();
            std::future::pending::<()>().await;
        });
        let stop = async {
            wait.await.unwrap();
            cancel.stop();
        };
        let (result, ()) = tokio::join!(work, stop);
        assert_eq!(result, None);
        assert!(gate.try_acquire().is_ok());
    }
}
