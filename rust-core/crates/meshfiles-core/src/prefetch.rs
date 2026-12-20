use std::collections::HashMap;
use std::future::Future;
use std::sync::Arc;

use tokio::sync::RwLock;
use tokio_util::sync::CancellationToken;

use crate::types::PreloadProgress;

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

/// Manages cancellable sliding-window prefetch jobs and folder preload progress.
#[derive(Clone, Default)]
pub struct PrefetchCoordinator {
    active_window_token: Arc<RwLock<Option<CancellationToken>>>,
    preload_tokens: Arc<RwLock<HashMap<String, CancellationToken>>>,
    preload_states: Arc<RwLock<HashMap<String, PreloadProgress>>>,
}

impl PrefetchCoordinator {
    pub fn new() -> Self {
        Self::default()
    }

    /// Cancels any previous sliding-window run and returns a fresh token for the new focus index.
    pub async fn begin_window(&self) -> CancellationToken {
        let mut guard = self.active_window_token.write().await;
        if let Some(prev) = guard.take() {
            prev.cancel();
        }
        let next = CancellationToken::new();
        *guard = Some(next.clone());
        next
    }

    /// Executes a sliding-window prefetch calling `fetcher` for each adjacent item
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
        let mut completed = 0usize;
        for idx in order {
            if token.is_cancelled() {
                break;
            }
            if fetcher(items[idx].clone(), token.clone()).await {
                completed += 1;
            }
        }
        completed
    }

    pub async fn register_preload(&self, task_id: String, folder_path: String, total_items: usize, total_bytes: u64) -> CancellationToken {
        let token = CancellationToken::new();
        self.preload_tokens.write().await.insert(task_id.clone(), token.clone());
        self.preload_states.write().await.insert(
            task_id.clone(),
            PreloadProgress {
                task_id,
                folder_path,
                items_done: 0,
                items_total: total_items,
                bytes_done: 0,
                bytes_total: total_bytes,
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
        if let Some(state) = self.preload_states.write().await.get_mut(task_id) {
            f(state);
        }
    }

    pub async fn cancel_preload(&self, task_id: &str) -> bool {
        if let Some(token) = self.preload_tokens.write().await.remove(task_id) {
            token.cancel();
            self.update_preload(task_id, |s| {
                s.cancelled = true;
                s.finished = true;
            })
            .await;
            return true;
        }
        false
    }

    pub async fn get_preload(&self, task_id: &str) -> Option<PreloadProgress> {
        self.preload_states.read().await.get(task_id).cloned()
    }
}
