use crate::{
    InboxItem, MediaKind, WhispCore,
    device::{Device, DeviceAccess},
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, core_at, sign_in},
};
use serde_json::{Value, json};
use std::{
    fs,
    path::Path,
    sync::{Arc, Condvar, Mutex},
    time::Duration,
};

/// A gate the mock server waits at, so a test decides when a response leaves.
#[derive(Default)]
struct Gate {
    open: Mutex<bool>,
    changed: Condvar,
}

impl Gate {
    fn open(&self) {
        *self.open.lock().expect("gate") = true;
        self.changed.notify_all();
    }
    fn wait(&self) {
        let open = self.open.lock().expect("gate");
        drop(
            self.changed
                .wait_timeout_while(open, Duration::from_secs(10), |open| !*open)
                .expect("gate"),
        );
    }
}

fn id(prefix: u32, n: usize) -> String {
    format!("{prefix:08x}-0000-4000-8000-{n:012x}")
}
fn message(n: usize) -> String {
    id(1, n)
}
fn conversation(n: usize) -> String {
    id(2, n)
}
fn receipt() -> String {
    id(3, 0)
}

/// `senders` friends with one unread whisp each, newest first (`d0`, `d1`,
/// ...). Every `mls.sync` and `friends.receiptMarkers` response waits for
/// `gate`; syncs then answer with `status`.
struct Server {
    server: MockServer,
    gate: Arc<Gate>,
    status: Arc<Mutex<u16>>,
}

fn server(senders: usize) -> Server {
    server_with(senders, false)
}

/// With `receipt`, the first friend row also has an icon to look up.
fn server_with(senders: usize, with_receipt: bool) -> Server {
    let gate = Arc::new(Gate::default());
    let status = Arc::new(Mutex::new(200));
    let (held, answer) = (Arc::clone(&gate), Arc::clone(&status));
    let server = MockServer::start_concurrent(move |request| match request.path.as_str() {
        "/api/trpc/messages.listVersion" => Response::trpc(json!("1"), None),
        "/api/trpc/messages.inbox" => {
            let rows: Vec<Value> = (0..senders)
                .map(|n| {
                    json!({"deliveryId": format!("d{n}"), "messageId": message(n),
                        "senderId": format!("u{n}"), "groupId": null, "fileUrl": "/media/1",
                        "mimeType": "application/vnd.whisp.mls.v1", "thumbhash": null,
                        "createdAt": format!("2026-01-01T00:00:{:02}.000Z", 59 - n),
                        "conversationId": conversation(n)})
                })
                .collect();
            let dates: serde_json::Map<String, Value> = (0..senders)
                .map(|n| (format!("{n}.createdAt"), json!(["Date"])))
                .collect();
            Response::trpc(json!(rows), Some(json!({"values": dates})))
        }
        "/api/trpc/friends.list" => {
            let mut rows: Vec<Value> = (0..senders)
                .map(|n| json!({"id": format!("u{n}"), "name": format!("friend {n}"), "image": null}))
                .collect();
            if with_receipt && let Some(row) = rows.first_mut() {
                row["lastReceipt"] = json!({"id": receipt(), "sentByMe": false});
            }
            Response::trpc(json!(rows), None)
        }
        "/api/trpc/friends.receiptMarkers" => {
            held.wait();
            Response::trpc(json!([]), None)
        }
        "/api/trpc/mls.sync" => {
            held.wait();
            std::thread::sleep(Duration::from_millis(20));
            let status = *answer.lock().expect("status");
            match status {
                200 => Response::trpc(
                    json!({"conversation": {"revision": 1}, "welcome": null, "events": [],
                        "retainedMessageIds": (0..senders).map(message).collect::<Vec<_>>()}),
                    None,
                ),
                // Drop the connection before the final chunk.
                0 => Response::bytes(200, b"").with_header("Transfer-Encoding", "chunked"),
                status => Response::trpc_error(status, "unavailable"),
            }
        }
        // Fails like the sync, so nothing becomes readable without one.
        "/api/trpc/mls.acknowledgeWelcome" => {
            let status = *answer.lock().expect("status");
            match status {
                200 => Response::trpc(json!({"ok": true}), None),
                0 => Response::bytes(200, b"").with_header("Transfer-Encoding", "chunked"),
                status => Response::trpc_error(status, "unavailable"),
            }
        }
        "/api/trpc/friends.incomingRequests" | "/api/trpc/groups.list" => {
            Response::trpc(json!([]), None)
        }
        "/api/auth/sign-out" => Response::json(200, &json!({"success": true})),
        path if path.starts_with("/api/trpc/") => Response::trpc(json!({"ok": true}), None),
        _ => Response::json(404, &Value::Null),
    });
    Server {
        server,
        gate,
        status,
    }
}

impl Server {
    fn count(&self, path: &str) -> usize {
        let requests = self.server.requests();
        requests.iter().filter(|r| r.path == path).count()
    }
}

async fn device(core: &WhispCore) -> Device {
    let session = core.active_session().await.expect("session");
    core.device(&session, DeviceAccess::CreateIfMissing)
        .await
        .expect("device")
}

/// Conversation `n` holds its whisp's authenticated descriptor. With
/// `joining`, its Welcome is not acknowledged yet, so the descriptor may only
/// be used after a sync finishes that, as for a new conversation.
fn store(device: &Device, n: usize, joining: bool) {
    let record = json!({"current": {
        "snapshot": "", "cursor": 1,
        "members": [{"deviceId": device.device_id, "userId": "user-1", "signatureKey": "k"}],
        "welcomeKeyPackageId": joining.then(|| id(4, n)),
        "descriptors": {message(n): {"version": 1, "messageId": message(n),
            "senderId": format!("u{n}"), "groupId": null, "key": "k", "mimeType": "video/mp4"}}
    }, "pending": null});
    let sealed = whisp_mls::seal_local(record.to_string(), device.storage_key.clone());
    fs::write(
        device
            .root
            .join(format!("conversations/{}.age", conversation(n))),
        whisp_mls::encode_base64(sealed.expect("seal")),
    )
    .expect("write record");
}

/// A signed-in core with a device and `senders` conversations being joined.
async fn joining(server: &Server, root: &Path, senders: usize) -> (Arc<WhispCore>, MemoryStore) {
    let store_ = MemoryStore::default();
    sign_in(&store_);
    let core = core_at(&server.server, root, &store_);
    core.restore_session().await.expect("restore");
    let device = device(&core).await;
    for n in 0..senders {
        store(&device, n, true);
    }
    (core, store_)
}

fn refreshing(core: &Arc<WhispCore>) -> tokio::task::JoinHandle<bool> {
    let core = Arc::clone(core);
    tokio::spawn(async move { core.refresh_inbox().await.is_ok() })
}

fn rows(core: &WhispCore) -> Vec<InboxItem> {
    core.inbox.latest().unwrap_or_default()
}
fn ids(core: &WhispCore) -> Vec<String> {
    rows(core).into_iter().map(|i| i.delivery_id).collect()
}
fn kinds(core: &WhispCore) -> Vec<Option<MediaKind>> {
    rows(core).into_iter().map(|i| i.media_kind).collect()
}

async fn eventually(what: &str, done: impl Fn() -> bool) {
    for _ in 0..500 {
        if done() {
            return;
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    panic!("timed out waiting for {what}");
}

#[tokio::test]
async fn rows_and_counts_show_before_any_icon_response_and_icons_never_reorder_them() {
    let server = server_with(5, true);
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = joining(&server, root.path(), 5).await;
    let refresh = refreshing(&core);
    eventually("rows while every sync is held", || rows(&core).len() == 5).await;
    let order = ids(&core);
    assert_eq!(order, ["d0", "d1", "d2", "d3", "d4"]);
    assert_eq!(kinds(&core), [None; 5]);
    assert_eq!(core.inbox_counts().direct_unread, 5);
    let friends = core.friends.latest().expect("friend rows");
    assert!(friends.iter().all(|friend| friend.unread_count == 1));
    assert!(refresh.await.expect("refresh"), "returns with the rows");

    server.gate.open();
    eventually("every icon", || kinds(&core) == [Some(MediaKind::Video); 5]).await;
    assert_eq!(ids(&core), order);
}

#[tokio::test]
async fn a_whisp_viewed_or_a_sender_blocked_while_icons_load_stays_gone() {
    let server = server(4);
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = joining(&server, root.path(), 4).await;
    let _refresh = refreshing(&core);
    eventually("rows while every sync is held", || rows(&core).len() == 4).await;
    let epoch = core.account_epoch();
    let hidden = core.update_lists(epoch, "viewing", || {
        core.acknowledged
            .lock()
            .expect("viewed")
            .insert("d1".into());
        core.deliveries.lock().expect("deliveries").remove("d1");
        let rest = rows(&core).into_iter().filter(|i| i.delivery_id != "d1");
        core.inbox.publish(rest.collect());
        core.publish_views();
        Ok(())
    });
    hidden.await.expect("hide the viewed whisp");
    core.block_user("u2".into()).await.expect("block");
    assert_eq!(ids(&core), ["d0", "d3"]);

    server.gate.open();
    eventually("the remaining icons", || {
        kinds(&core) == [Some(MediaKind::Video); 2]
    })
    .await;
    assert_eq!(ids(&core), ["d0", "d3"]);
    assert_eq!(core.inbox_counts().direct_unread, 2);
}

#[tokio::test]
async fn a_known_icon_survives_refreshes_and_relaunch_without_reading_it_again() {
    let server = server(1);
    server.gate.open();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, keys) = joining(&server, root.path(), 1).await;
    core.refresh_inbox().await.expect("refresh");
    eventually("the icon", || kinds(&core) == [Some(MediaKind::Video)]).await;
    // Nothing on this device can verify it again.
    let record = format!("conversations/{}.age", conversation(0));
    fs::remove_file(device(&core).await.root.join(record)).expect("forget");
    *server.status.lock().expect("status") = 503;

    let items = core.refresh_inbox().await.expect("refresh");
    assert_eq!(items[0].media_kind, Some(MediaKind::Video));
    assert_eq!(kinds(&core), [Some(MediaKind::Video)]);
    let relaunched = core_at(&server.server, root.path(), &keys);
    relaunched.restore_session().await.expect("restore");
    let items = relaunched.refresh_inbox().await.expect("refresh");
    assert_eq!(items[0].media_kind, Some(MediaKind::Video));
}

#[tokio::test]
async fn a_failed_sync_keeps_the_row_and_an_explicit_refresh_retries_it() {
    let server = server(2);
    server.gate.open();
    *server.status.lock().expect("status") = 503;
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = joining(&server, root.path(), 2).await;
    core.refresh_inbox()
        .await
        .expect("a failed icon never fails the refresh");
    eventually("both attempts", || {
        server.count("/api/trpc/mls.acknowledgeWelcome") == 2
    })
    .await;
    assert_eq!(kinds(&core), [None; 2]);
    assert!(
        core.deliveries
            .lock()
            .expect("deliveries")
            .contains_key("d0"),
        "still openable"
    );
    *server.status.lock().expect("status") = 200;
    core.refresh_inbox().await.expect("refresh");
    eventually("the retried icons", || {
        kinds(&core) == [Some(MediaKind::Video); 2]
    })
    .await;
}

#[tokio::test]
async fn signing_out_while_icons_load_publishes_nothing_and_stops_syncing() {
    let server = server(5);
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = joining(&server, root.path(), 5).await;
    let _refresh = refreshing(&core);
    eventually("rows while every sync is held", || rows(&core).len() == 5).await;
    core.sign_out().await.expect("sign out");
    let started = server.count("/api/trpc/mls.sync");
    server.gate.open();
    tokio::time::sleep(Duration::from_millis(300)).await;
    assert_eq!(rows(&core), []);
    assert_eq!(core.friends.latest(), Some(Vec::new()));
    // The sync held at the gate is counted once it is answered; none follows.
    assert!(server.count("/api/trpc/mls.sync") <= started + 1);
}

#[tokio::test]
async fn other_device_work_runs_between_icon_syncs() {
    let server = server(8);
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = joining(&server, root.path(), 8).await;
    let _refresh = refreshing(&core);
    eventually("rows while every sync is held", || rows(&core).len() == 8).await;
    let waiting = {
        let core = Arc::clone(&core);
        tokio::spawn(async move {
            let _device = device(&core).await;
            kinds(&core).iter().filter(|kind| kind.is_none()).count()
        })
    };
    tokio::time::sleep(Duration::from_millis(100)).await;
    server.gate.open();
    let remaining = waiting.await.expect("device work");
    assert!(remaining > 0, "waited for every sync");
}

#[tokio::test]
async fn a_connection_lost_while_icons_load_is_retried_by_the_next_poll() {
    let server = server(3);
    server.gate.open();
    *server.status.lock().expect("status") = 0;
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = joining(&server, root.path(), 3).await;
    core.poll().await;
    eventually("failed icon task to finish", || {
        core.icons.lock().expect("icons").task.is_none()
    })
    .await;
    assert_eq!(kinds(&core), [None; 3]);
    assert!(server.count("/api/trpc/mls.acknowledgeWelcome") > 0);
    *server.status.lock().expect("status") = 200;
    core.poll().await;
    eventually("every icon", || kinds(&core) == [Some(MediaKind::Video); 3]).await;
}

#[tokio::test]
async fn rows_do_not_wait_for_a_send_holding_the_device() {
    let server = server(2);
    server.gate.open();
    let root = tempfile::tempdir().expect("temp dir");
    let (core, _store) = joining(&server, root.path(), 2).await;
    let opened = device(&core).await;
    let send = crate::device::lease(&opened.root).await.expect("lease");
    tokio::time::timeout(Duration::from_secs(5), core.refresh_inbox())
        .await
        .expect("rows while the lease is held")
        .expect("refresh");
    assert_eq!(kinds(&core), [None; 2]);
    drop(send);
    eventually("every icon", || kinds(&core) == [Some(MediaKind::Video); 2]).await;
}
