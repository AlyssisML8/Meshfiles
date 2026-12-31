use std::collections::HashMap;
use std::future::Future;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::Instant;

use futures_util::StreamExt;
use tokio::sync::RwLock;
use tokio_util::sync::CancellationToken;

use crate::types::PreloadProgress;

const DEFAULT_WINDOW_CONCURRENCY: usize = 2;

/// Computes adjacent indices around `active_index` inside `[0, total_len)`
/// ordered from closest distance outward (`+1, -1, +2, -2, ...`).
pub fn window_order(active_index: usize, total_len: usize, radius: usize) -> Vec<usize> {
    if total_len == 0 || active_index >= total_len {
        return Vec::new();
    }
    let clamped = radius.clamp(1, 5);
    let mut order = Vec::with_capacity(clamped * 2);
    for dist in 1..=clamped {
        if let Some(next) = active_index.checked_add(dist) {
            if next < total_len {
                order.push(next);
            }
        }
        if let Some(prev) = active_index.checked_sub(dist) {
            order.push(prev);
        }
    }
    order
}

/// Manages cancellable sliding-window prefetch jobs (bounded concurrency)
/// and folder preload progress with throughput & ETA tracking.
#[derive(Clone, Default)]
pub struct PrefetchCoordinator {
    active_window_token: Arc<RwLock<Option<CancellationToken>>>,
    preload_tokens: Arc<RwLock<HashMap<String, CancellationToken>>>,
    preload_states: Arc<RwLock<HashMap<String, PreloadProgress>>>,
    preload_started: Arc<RwLock<HashMap<String, Instant>>>,
}

impl PrefetchCoordinator {
    pub fn new() -> Self {
        Self::default()
    }

    pub async fn begin_window(&self) -> CancellationToken {
        let mut guard = self.active_window_token.write().await;
        if let Some(prev) = guard.take() {
            prev.cancel();
        }
        let next = CancellationToken::new();
        *guard = Some(next.clone());
        next
    }

    /// Executes a sliding-window prefetch with bounded concurrency (2 in flight)
    /// closest-first until all finish or a newer swipe cancels `token`.
    pub async fn run_window<F, Fut>(
        &self,
        active_index: usize,
        items: Vec<String>,
        radius: usize,
        fetcher: F,
    ) -> usize
    where
        F: Fn(String, CancellationToken) -> Fut,
        Fut: Future<Output = bool>,
    {
        let token = self.begin_window().await;
        let order = window_order(active_index, items.len(), radius);
        let completed = Arc::new(AtomicUsize::new(0));
        futures_util::stream::iter(order)
            .for_each_concurrent(DEFAULT_WINDOW_CONCURRENCY, |idx| {
                let item = items[idx].clone();
                let token = token.clone();
                let fetcher = &fetcher;
                let completed = completed.clone();
                async move {
                    if token.is_cancelled() {
                        return;
                    }
                    if fetcher(item, token).await {
                        completed.fetch_add(1, Ordering::Relaxed);
                    }
                }
            })
            .await;
        completed.load(Ordering::Relaxed)
    }

    pub async fn register_preload(
        &self,
        task_id: String,
        folder_path: String,
        total_items: usize,
        total_bytes: u64,
    ) -> CancellationToken {
        let token = CancellationToken::new();
        self.preload_tokens.write().await.insert(task_id.clone(), token.clone());
        self.preload_started.write().await.insert(task_id.clone(), Instant::now());
        self.preload_states.write().await.insert(
            task_id.clone(),
            PreloadProgress {
                task_id,
                folder_path,
                items_done: 0,
                items_total: total_items,
                bytes_done: 0,
                bytes_total: total_bytes,
                bytes_per_sec: 0,
                eta_secs: None,
                errors: 0,
                finished: false,
                cancelled: false,
            },
        );
        token
    }

    pub async fn update_preload<F>(&self, task_id: &str, f: F)
    where
        F: FnOnce(&mut PreloadProgress),
    {
        let elapsed_secs = self
            .preload_started
            .read()
            .await
            .get(task_id)
            .map(|t| t.elapsed().as_secs_f64())
            .unwrap_or(0.0);
        if let Some(state) = self.preload_states.write().await.get_mut(task_id) {
            f(state);
            if elapsed_secs > 0.1 && state.bytes_done > 0 {
                let bps = (state.bytes_done as f64 / elapsed_secs) as u64;
                state.bytes_per_sec = bps;
                state.eta_secs = if bps > 0 && state.bytes_total > state.bytes_done {
                    Some((state.bytes_total - state.bytes_done) / bps)
                } else {
                    Some(0)
                };
            }
        }
    }

    pub async fn cancel_preload(&self, task_id: &str) -> bool {
        self.preload_started.write().await.remove(task_id);
        if let Some(token) = self.preload_tokens.write().await.remove(task_id) {
            token.cancel();
            self.update_preload(task_id, |s| {
                s.cancelled = true;
                s.finished = true;
                s.eta_secs = None;
            })
            .await;
            return true;
        }
        false
    }

    pub async fn cancel_all_preloads(&self) -> usize {
        let tokens: Vec<(String, CancellationToken)> =
            self.preload_tokens.write().await.drain().collect();
        self.preload_started.write().await.clear();
        let count = tokens.len();
        let mut states = self.preload_states.write().await;
        for (id, token) in tokens {
            token.cancel();
            if let Some(s) = states.get_mut(&id) {
                s.cancelled = true;
                s.finished = true;
                s.eta_secs = None;
            }
        }
        count
    }

    pub async fn get_preload(&self, task_id: &str) -> Option<PreloadProgress> {
        self.preload_states.read().await.get(task_id).cloned()
    }
}
