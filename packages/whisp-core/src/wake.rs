//! Keeps core futures from being woken inline on a foreign caller's thread.
//!
//! UniFFI 0.31 calls the foreign continuation while holding the woken
//! future's scheduler lock, and Kotlin resumes a `Dispatchers.Main.immediate`
//! coroutine inline when the wake arrives on the main thread: it polls the
//! future again under that lock, and the app hangs. Any wake raised on the
//! main thread takes that path, such as a lock released, a result shared, or
//! a pooled HTTP connection handed over (hyper's pool wakes its waiter under
//! the pool lock) by another core future's poll or drop there, including a
//! cancelled call freed there. `foreign_poll` models it.
//!
//! `detached` polls a future with a waker that forwards each wake from a
//! runtime task instead of the thread that raised it. Every async export
//! runs its body through it (`#[whisp_core_macros::export]`, enforced by
//! `no_async_export_bypasses_the_wake_boundary`), so no foreign waker is ever
//! woken by core or dependency code directly. UniFFI 0.33 invokes callbacks
//! outside the scheduler lock, but that alone would still let a dependency
//! that wakes under its own lock (hyper's pool) be polled reentrantly there.
//! `AsyncMutex` and `SessionReads` also wake off the releasing thread, which
//! keeps internal waits safe for test drivers that bypass the exports.
use std::{
    future::Future,
    sync::{
        Arc,
        atomic::{AtomicBool, Ordering},
    },
    task::{Context, Wake, Waker},
};

/// A `tokio::sync::Mutex` whose waiters are woken off the releasing thread.
pub(crate) struct AsyncMutex<T>(Arc<tokio::sync::Mutex<T>>);

impl<T> AsyncMutex<T> {
    pub(crate) fn new(value: T) -> Self {
        Self(Arc::new(tokio::sync::Mutex::new(value)))
    }

    pub(crate) async fn lock(&self) -> tokio::sync::MutexGuard<'_, T> {
        detached(self.0.lock()).await
    }

    pub(crate) async fn lock_owned(&self) -> tokio::sync::OwnedMutexGuard<T> {
        detached(Arc::clone(&self.0).lock_owned()).await
    }
}

impl<T: Default> Default for AsyncMutex<T> {
    fn default() -> Self {
        Self::new(T::default())
    }
}

/// Runs `future`, delivering each of its wakes to the caller from a runtime
/// task. Outside a runtime (never the case under UniFFI) wakes pass through.
pub(crate) async fn detached<F: Future>(future: F) -> F::Output {
    let mut future = std::pin::pin!(future);
    // The caller's waker and the forwarding waker that wraps it.
    let mut forwarding: Option<(Waker, Waker)> = None;
    std::future::poll_fn(move |cx| {
        let Ok(runtime) = tokio::runtime::Handle::try_current() else {
            return future.as_mut().poll(cx);
        };
        let waker = match &forwarding {
            Some((target, hop)) if target.will_wake(cx.waker()) => hop.clone(),
            _ => {
                let hop = Waker::from(Arc::new(Hop {
                    target: cx.waker().clone(),
                    runtime,
                    scheduled: AtomicBool::new(false),
                }));
                forwarding = Some((cx.waker().clone(), hop.clone()));
                hop
            }
        };
        future.as_mut().poll(&mut Context::from_waker(&waker))
    })
    .await
}

struct Hop {
    target: Waker,
    runtime: tokio::runtime::Handle,
    /// A forward is queued; later wakes before it runs are coalesced.
    scheduled: AtomicBool,
}

impl Wake for Hop {
    fn wake(self: Arc<Self>) {
        self.wake_by_ref();
    }

    fn wake_by_ref(self: &Arc<Self>) {
        if self.scheduled.swap(true, Ordering::AcqRel) {
            return;
        }
        let hop = Arc::clone(self);
        drop(self.runtime.spawn(async move {
            // A read-modify-write, not a store: it reads the latest `swap` of
            // every wake coalesced into this forward and acquires it, so what
            // those wakers published happens before the poll this wake causes.
            // A plain store acquires nothing, and on weakly ordered hardware
            // (ARM phones) that poll could miss their update: a lost wakeup.
            hop.scheduled.swap(false, Ordering::AcqRel);
            hop.target.wake_by_ref();
        }));
    }
}

#[cfg(test)]
mod tests {
    use crate::foreign_poll::{run_on_main, runtime};
    use std::sync::Mutex;
    use tokio::sync::oneshot;

    /// A stand-in export whose wait is woken by another export's poll or drop.
    #[derive(uniffi::Object)]
    struct Probe {
        sender: Mutex<Option<oneshot::Sender<()>>>,
        receiver: Mutex<Option<oneshot::Receiver<()>>>,
    }

    #[whisp_core_macros::export]
    impl Probe {
        async fn wait(&self) {
            let receiver = self.receiver.lock().expect("receiver").take();
            if let Some(receiver) = receiver {
                let _ = receiver.await;
            }
        }

        /// Wakes `wait` from this poll, on the calling thread.
        async fn release(&self) {
            drop(self.sender.lock().expect("sender").take());
        }

        /// Wakes `wait` when this future is dropped.
        async fn hold(&self) {
            let _sender = self.sender.lock().expect("sender").take();
            std::future::pending::<()>().await;
        }
    }

    fn probe() -> std::sync::Arc<Probe> {
        let (sender, receiver) = oneshot::channel();
        std::sync::Arc::new(Probe {
            sender: Mutex::new(Some(sender)),
            receiver: Mutex::new(Some(receiver)),
        })
    }

    /// Rust sources under `directory`, including nested modules.
    fn sources(directory: &std::path::Path, found: &mut Vec<std::path::PathBuf>) {
        for entry in std::fs::read_dir(directory).expect("source directory") {
            let path = entry.expect("source entry").path();
            if path.is_dir() {
                sources(&path, found);
            } else if path.extension().is_some_and(|extension| extension == "rs") {
                found.push(path);
            }
        }
    }

    /// The item an attribute ending at `rest`'s start applies to: up to its
    /// matching closing brace, or the end of a braceless item.
    fn item_after(rest: &str) -> &str {
        let mut depth = 0usize;
        for (index, character) in rest.char_indices() {
            match character {
                '{' => depth += 1,
                '}' if depth == 1 => return &rest[..=index],
                '}' => depth = depth.saturating_sub(1),
                ';' if depth == 0 => return &rest[..=index],
                _ => {}
            }
        }
        rest
    }

    /// Every async export goes through `whisp_core_macros::export`: no tokio
    /// UniFFI export, and no plain `uniffi::export` item with an `async fn`,
    /// in any module.
    #[test]
    fn no_async_export_bypasses_the_wake_boundary() {
        let tokio_export = concat!("uniffi::export(async_", "runtime");
        let plain_export = concat!("#[uniffi::", "export");
        let mut files = Vec::new();
        sources(
            &std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src"),
            &mut files,
        );
        assert!(files.len() > 20, "found only {files:?}");
        let mut bypassing = Vec::new();
        for path in files {
            let text = std::fs::read_to_string(&path).unwrap_or_default();
            if text.contains(tokio_export) {
                bypassing.push(format!("{}: tokio export", path.display()));
            }
            for (start, _) in text.match_indices(plain_export) {
                let rest = &text[start..];
                let attribute_end = rest.find(']').map_or(rest.len(), |end| end + 1);
                if item_after(&rest[attribute_end..]).contains("async fn") {
                    bypassing.push(format!("{}: async fn in a plain export", path.display()));
                }
            }
        }
        assert!(
            bypassing.is_empty(),
            "use #[whisp_core_macros::export] for async exports: {bypassing:?}"
        );
    }

    #[test]
    fn the_export_check_sees_async_fns_in_plain_exports() {
        let plain = concat!(
            "#[uniffi::",
            "export]\nimpl A {\n    pub async fn b(&self) {}\n}"
        );
        let rest = &plain[plain.find(']').expect("attribute") + 1..];
        assert!(item_after(rest).contains("async fn"));
        let sync = concat!(
            "#[uniffi::",
            "export]\npub fn c() -> u8 { 1 }\nasync fn d() {}"
        );
        let rest = &sync[sync.find(']').expect("attribute") + 1..];
        assert!(!item_after(rest).contains("async fn"));
    }

    #[test]
    fn an_export_woken_by_another_exports_poll_on_the_main_thread_is_not_reentered() {
        let runtime = runtime();
        let probe = probe();
        let finished = run_on_main(&runtime, 2, move |main| {
            let waiter = std::sync::Arc::clone(&probe);
            main.start("wait", async move { waiter.wait().await });
            main.start("release", async move { probe.release().await });
        });
        assert_eq!(finished.map(|names| names.len()), Ok(2));
    }

    #[test]
    fn an_export_woken_by_freeing_another_export_on_the_main_thread_is_not_reentered() {
        let runtime = runtime();
        let probe = probe();
        let finished = run_on_main(&runtime, 1, move |main| {
            let waiter = std::sync::Arc::clone(&probe);
            main.start("wait", async move { waiter.wait().await });
            let holder = main.start("hold", async move { probe.hold().await });
            main.free(&holder);
        });
        assert_eq!(finished.map(|names| names.len()), Ok(1));
    }
}
