//! A source request has its own reply channel. Replacing the job also
//! discards any old reply already queued for the next UI frame.
use std::{future::Future, time::Duration};
use tokio::{runtime::Runtime, sync::oneshot, task::JoinHandle};

pub struct Job<T> {
    result: oneshot::Receiver<Result<T, String>>,
    task: JoinHandle<()>,
}
impl<T: Send + 'static> Job<T> {
    pub fn start(
        rt: &Runtime,
        ctx: egui::Context,
        limit: Duration,
        work: impl Future<Output = Result<T, String>> + Send + 'static,
    ) -> Self {
        let (send, result) = oneshot::channel();
        let task = rt.spawn(async move {
            let reply = tokio::time::timeout(limit, work)
                .await
                .unwrap_or_else(|_| Err("连接超时，请重试".into()));
            if send.send(reply).is_ok() {
                ctx.request_repaint();
            }
        });
        Self { result, task }
    }
    pub fn poll(&mut self) -> Option<Result<T, String>> {
        match self.result.try_recv() {
            Ok(reply) => Some(reply),
            Err(oneshot::error::TryRecvError::Empty) => None,
            Err(oneshot::error::TryRecvError::Closed) => Some(Err("连接任务已中断，请重试".into())),
        }
    }
}
impl<T> Drop for Job<T> {
    fn drop(&mut self) {
        self.task.abort();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn runtime() -> Runtime {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_time()
            .build()
            .unwrap()
    }
    fn finish<T: Send + 'static>(job: &mut Job<T>) -> Result<T, String> {
        let start = std::time::Instant::now();
        loop {
            if let Some(r) = job.poll() {
                return r;
            }
            assert!(start.elapsed() < Duration::from_secs(3));
            std::thread::sleep(Duration::from_millis(1));
        }
    }
    #[test]
    fn slow_source_does_not_block_or_overwrite_next() {
        let rt = runtime();
        let ctx = egui::Context::default();
        let (release, wait) = oneshot::channel::<()>();
        let mut job = Job::start(&rt, ctx.clone(), Duration::from_secs(5), async move {
            let _ = wait.await;
            Ok(1)
        });
        for _ in 0..1000 {
            assert!(job.poll().is_none());
        }
        job = Job::start(&rt, ctx, Duration::from_secs(1), async { Ok(2) });
        let _ = release.send(());
        assert_eq!(finish(&mut job), Ok(2));
    }
    #[test]
    fn timeout_and_retry() {
        let rt = runtime();
        let ctx = egui::Context::default();
        let mut job = Job::<u8>::start(
            &rt,
            ctx.clone(),
            Duration::from_millis(25),
            std::future::pending(),
        );
        assert!(finish(&mut job).unwrap_err().contains("超时"));
        let mut next = Job::start(&rt, ctx, Duration::from_secs(1), async { Ok(7) });
        assert_eq!(finish(&mut next), Ok(7));
    }
    #[test]
    fn cancel_drops_pending_work() {
        let rt = runtime();
        let (tx, rx) = oneshot::channel::<()>();
        let job = Job::<()>::start(
            &rt,
            egui::Context::default(),
            Duration::from_secs(5),
            async move {
                let _ = rx.await;
                Ok(())
            },
        );
        drop(job);
        let start = std::time::Instant::now();
        while !tx.is_closed() {
            assert!(start.elapsed() < Duration::from_secs(2));
            std::thread::yield_now();
        }
    }

    #[test]
    fn fast_reselection_discards_finished_and_pending_replies() {
        let rt = runtime();
        let ctx = egui::Context::default();
        let mut current = Job::start(&rt, ctx.clone(), Duration::from_secs(2), async {
            Ok(0usize)
        });
        let start = std::time::Instant::now();
        while !current.task.is_finished() {
            assert!(start.elapsed() < Duration::from_secs(2));
            std::thread::yield_now();
        }
        for i in 1..=100 {
            current = Job::start(&rt, ctx.clone(), Duration::from_secs(2), async move {
                if i % 2 == 1 {
                    std::future::pending::<()>().await;
                }
                Ok(i)
            });
        }
        assert_eq!(finish(&mut current), Ok(100));
    }
}
