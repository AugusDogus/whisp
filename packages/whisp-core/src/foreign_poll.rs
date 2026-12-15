//! Test model of how the Android app polls core futures.
//!
//! UniFFI 0.31 (`uniffi_core::ffi::rustfuture`) invokes the foreign
//! continuation while holding the woken future's scheduler lock, and its
//! `poll` takes that same lock first (`is_cancelled`). Kotlin resumes the
//! continuation inline when the coroutine's dispatcher needs no dispatch:
//! `Dispatchers.Main.immediate` (every `viewModelScope`) on the main thread.
//! The resumed loop polls the future again before the callback returns.
//!
//! So a core future woken *on the main thread* (by another future's poll or
//! drop there) is polled reentrantly under its own scheduler lock, and the
//! app hangs on a futex. This model reproduces that path with the same lock
//! order, and reports the reentrant poll instead of deadlocking. A wake from
//! any other thread is posted to the main thread, as `Dispatchers.Main` does.
use std::{
    cell::RefCell,
    collections::VecDeque,
    future::Future,
    pin::Pin,
    sync::{Arc, Mutex, mpsc},
    task::{Context, Wake, Waker},
    thread::ThreadId,
    time::Duration,
};

type Job = Box<dyn FnOnce() + Send>;
type Boxed = Pin<Box<dyn Future<Output = ()> + Send>>;

#[derive(Clone, Copy, PartialEq, Eq)]
enum Scheduler {
    Empty,
    Waked,
    Set,
}

struct Main {
    thread: ThreadId,
    post: mpsc::Sender<Job>,
    finished: mpsc::Sender<&'static str>,
    violations: Mutex<Vec<String>>,
}

/// One UniFFI `RustFuture` as the Kotlin glue drives it.
pub(crate) struct Foreign {
    name: &'static str,
    future: Mutex<Option<Boxed>>,
    scheduler: Mutex<Scheduler>,
    main: Arc<Main>,
}

thread_local! {
    /// Futures whose scheduler lock this thread holds while waking them.
    static WAKING: RefCell<Vec<usize>> = const { RefCell::new(Vec::new()) };
    /// kotlinx's unconfined event loop: nested inline resumptions queue.
    static UNCONFINED: RefCell<Option<VecDeque<Job>>> = const { RefCell::new(None) };
}

impl Foreign {
    fn id(self: &Arc<Self>) -> usize {
        Arc::as_ptr(self) as usize
    }

    fn poll(self: &Arc<Self>) {
        let id = self.id();
        if WAKING.with(|waking| waking.borrow().contains(&id)) {
            self.main
                .violations
                .lock()
                .expect("violations")
                .push(format!(
                    "{} was polled inline on the main thread while its waker held the \
                     UniFFI scheduler lock (the app hangs here)",
                    self.name
                ));
            return;
        }
        loop {
            // `RustFuture::poll` checks `is_cancelled()` under this lock.
            drop(self.scheduler.lock().expect("scheduler"));
            let waker = Waker::from(Arc::clone(self));
            let ready = {
                let mut slot = self.future.lock().expect("future");
                match slot.as_mut() {
                    Some(future) => future
                        .as_mut()
                        .poll(&mut Context::from_waker(&waker))
                        .is_ready(),
                    None => return,
                }
            };
            if ready {
                drop(self.future.lock().expect("future").take());
                let _ = self.main.finished.send(self.name);
                return;
            }
            let mut scheduler = self.scheduler.lock().expect("scheduler");
            if *scheduler == Scheduler::Waked {
                // Woken during its own poll: Kotlin resumes before it
                // suspends, so the loop polls again without nesting.
                *scheduler = Scheduler::Empty;
                continue;
            }
            *scheduler = Scheduler::Set;
            return;
        }
    }

    /// The Kotlin continuation callback.
    fn resume(self: &Arc<Self>) {
        let this = Arc::clone(self);
        if std::thread::current().id() != self.main.thread {
            let _ = self.main.post.send(Box::new(move || this.poll()));
            return;
        }
        let job: Job = Box::new(move || this.poll());
        let job = UNCONFINED.with(|queue| match queue.borrow_mut().as_mut() {
            Some(queue) => {
                queue.push_back(job);
                None
            }
            None => Some(job),
        });
        let Some(job) = job else { return };
        UNCONFINED.with(|queue| *queue.borrow_mut() = Some(VecDeque::new()));
        job();
        while let Some(next) = UNCONFINED.with(|queue| queue.borrow_mut().as_mut()?.pop_front()) {
            next();
        }
        UNCONFINED.with(|queue| *queue.borrow_mut() = None);
    }
}

impl Wake for Foreign {
    fn wake(self: Arc<Self>) {
        self.wake_by_ref();
    }

    fn wake_by_ref(self: &Arc<Self>) {
        let mut scheduler = self.scheduler.lock().expect("scheduler");
        match *scheduler {
            Scheduler::Set => {
                *scheduler = Scheduler::Empty;
                // UniFFI calls the continuation with the lock still held.
                let id = self.id();
                WAKING.with(|waking| waking.borrow_mut().push(id));
                self.resume();
                WAKING.with(|waking| waking.borrow_mut().retain(|held| *held != id));
            }
            Scheduler::Empty => *scheduler = Scheduler::Waked,
            Scheduler::Waked => {}
        }
    }
}

/// Starts and frees futures on the model main thread.
pub(crate) struct MainThread {
    main: Arc<Main>,
}

impl MainThread {
    /// Polls `future` once on the main thread, as a coroutine's first call.
    pub(crate) fn start(
        &self,
        name: &'static str,
        future: impl Future<Output = ()> + Send + 'static,
    ) -> Arc<Foreign> {
        let foreign = Arc::new(Foreign {
            name,
            future: Mutex::new(Some(Box::pin(future))),
            scheduler: Mutex::new(Scheduler::Empty),
            main: Arc::clone(&self.main),
        });
        foreign.poll();
        foreign
    }

    /// `rust_future_free` after the coroutine is cancelled: drops the future
    /// on the main thread.
    pub(crate) fn free(&self, foreign: &Arc<Foreign>) {
        drop(foreign.future.lock().expect("future").take());
    }
}

/// Runs `setup` on a model main thread inside `runtime`, then services posted
/// resumptions until `expected` futures finish. Errors with every reentrant
/// poll, or when the main thread stops making progress.
pub(crate) fn run_on_main(
    runtime: &tokio::runtime::Runtime,
    expected: usize,
    setup: impl FnOnce(&MainThread) + Send + 'static,
) -> Result<Vec<&'static str>, String> {
    let handle = runtime.handle().clone();
    let (report, outcome) = mpsc::channel();
    std::thread::spawn(move || {
        let _runtime = handle.enter();
        let (post, jobs) = mpsc::channel::<Job>();
        let (finished, done) = mpsc::channel();
        let main = Arc::new(Main {
            thread: std::thread::current().id(),
            post,
            finished,
            violations: Mutex::new(Vec::new()),
        });
        let thread = MainThread {
            main: Arc::clone(&main),
        };
        setup(&thread);
        let mut names = Vec::new();
        let result = loop {
            names.extend(done.try_iter());
            let violations = main.violations.lock().expect("violations").clone();
            if !violations.is_empty() {
                break Err(violations.join("; "));
            }
            if names.len() >= expected {
                break Ok(names);
            }
            match jobs.recv_timeout(Duration::from_secs(10)) {
                Ok(job) => job(),
                Err(_) => break Err(format!("finished only {names:?} of {expected}")),
            }
        };
        let _ = report.send(result);
    });
    outcome
        .recv_timeout(Duration::from_secs(30))
        .unwrap_or_else(|_| Err("the model main thread deadlocked".into()))
}

pub(crate) fn runtime() -> tokio::runtime::Runtime {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
        .expect("runtime")
}
