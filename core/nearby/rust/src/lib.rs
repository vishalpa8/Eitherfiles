//! Nearvolt's transfer engine for Aether Files.
//!
//! Kotlin calls [call] with a command name and JSON arguments and gets JSON back,
//! `{"error": "..."}` when the command failed. Connection events wait in one queue
//! that Kotlin drains with [next_event]. Every event names the session it belongs
//! to, so a closing session's last events can't be taken for the next one's.

use std::collections::HashMap;
use std::fs::{self, File};
use std::future::Future;
use std::net::{IpAddr, SocketAddr};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{mpsc as std_mpsc, Arc, Mutex, OnceLock};
use std::time::{Duration, UNIX_EPOCH};

use anyhow::{bail, Context, Result};
use futures::FutureExt;
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use nearvolt_core::protocol::{FileEntry, SKIP_VERSION};
use nearvolt_core::transfer as core_kind;
use nearvolt_core::util::AbortOnDrop;
use nearvolt_core::{
    connect as connect_peer, plan_batches, Approver, Command, Event, EventSender, FileSet,
    Identity, Peer, Progress, ReceiveOptions, Receiver, Request, SendOptions, SourceOpener, Stats,
    Summary, TcpLink, Ticket, WifiDirect, MAX_FILES_PER_BATCH,
};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tokio::runtime::Runtime;
use tokio::sync::{mpsc, oneshot};

/// The UI never needs progress more often than this.
const PROGRESS_INTERVAL: Duration = Duration::from_millis(150);

/// A dropped link is retried this long, then the connection ends with a message.
const RECONNECT_FOR: Duration = Duration::from_secs(5 * 60);

/// The app lists up to this many files of a batch, by name and size; the rest are counted.
const MAX_LISTED_FILES: usize = core_kind::LISTED_FILES;

struct Engine {
    identity: Identity,
    device_name: String,
    runtime: Runtime,
    receiving: Mutex<Option<Receiving>>,
    sending: Mutex<Option<Sending>>,
}

/// Questions put to the user and not yet answered, by request id.
type Pending = Arc<Mutex<HashMap<u64, oneshot::Sender<bool>>>>;

struct Receiving {
    session: u64,
    receiver: Arc<Receiver>,
    pending: Pending,
    _task: AbortOnDrop<()>,
}

struct Sending {
    session: u64,
    commands: mpsc::UnboundedSender<Command>,
    stats: Arc<Stats>,
    _task: AbortOnDrop<()>,
}

struct PendingGuard {
    pending: Pending,
    id: u64,
}

impl Drop for PendingGuard {
    fn drop(&mut self) {
        lock_unpoisoned(&self.pending).remove(&self.id);
    }
}

fn lock_unpoisoned<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

static ENGINE: OnceLock<Engine> = OnceLock::new();
static START_LOCK: Mutex<()> = Mutex::new(());
static NEXT_SESSION: AtomicU64 = AtomicU64::new(1);

struct Queue {
    tx: std_mpsc::Sender<String>,
    rx: Mutex<std_mpsc::Receiver<String>>,
}

fn queue() -> &'static Queue {
    static QUEUE: OnceLock<Queue> = OnceLock::new();
    QUEUE.get_or_init(|| {
        let (tx, rx) = std_mpsc::channel();
        Queue {
            tx,
            rx: Mutex::new(rx),
        }
    })
}

fn engine() -> Result<&'static Engine> {
    ENGINE.get().context("the engine has not started")
}

/// One event for the app. Only the fields that apply to `kind` are present.
#[derive(Serialize, Default)]
#[serde(rename_all = "camelCase")]
struct Out {
    session: u64,
    kind: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    text: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    route: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    failure: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    request: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    batch: Option<u32>,
    done_bytes: u64,
    total_bytes: u64,
    done_files: u64,
    total_files: u64,
    /// For `listing`: the batch's files in order, up to `MAX_LISTED_FILES`.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    files: Vec<Listed>,
    /// For `files`: the batch's files moving now, as (index, bytes done).
    #[serde(skip_serializing_if = "Vec::is_empty")]
    active: Vec<(u32, u64)>,
    /// For `files`: indexes of files that finished, and that were skipped, since the last report.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    finished: Vec<u32>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    skipped: Vec<u32>,
}

/// One file of a batch as the app lists it.
#[derive(Serialize, Default)]
struct Listed {
    path: String,
    size: u64,
}

fn listed<'a>(files: impl Iterator<Item = (&'a str, u64)>) -> Vec<Listed> {
    files
        .take(MAX_LISTED_FILES)
        .map(|(path, size)| Listed {
            path: path.to_owned(),
            size,
        })
        .collect()
}

impl Out {
    fn new(session: u64, kind: &'static str) -> Self {
        Self {
            session,
            kind,
            ..Default::default()
        }
    }

    fn batch(session: u64, kind: &'static str, batch: u32, files: u64, bytes: u64) -> Self {
        Self {
            batch: Some(batch),
            total_files: files,
            total_bytes: bytes,
            ..Self::new(session, kind)
        }
    }

    fn progress(mut self, p: Progress) -> Self {
        self.done_bytes = p.done_bytes;
        self.total_bytes = p.total_bytes;
        self.done_files = p.done_files;
        self.total_files = p.total_files;
        self
    }

    fn send(self) {
        if let Ok(text) = serde_json::to_string(&self) {
            let _ = queue().tx.send(text);
        }
    }
}

fn failure_name(kind: core_kind::FailureKind) -> &'static str {
    use core_kind::FailureKind as K;
    match kind {
        K::DiskFull => "diskFull",
        K::CannotSaveFile => "cannotSaveFile",
        K::CannotReadFile => "cannotReadFile",
        K::FileDamaged => "fileDamaged",
        K::Declined => "declined",
        K::Busy => "busy",
        K::OtherPhoneGone => "otherPhoneGone",
        K::CannotReach => "cannotReach",
        K::OldVersion => "oldVersion",
        K::TooBig => "tooBig",
        K::Cancelled => "cancelled",
        K::Other => "other",
    }
}

#[derive(Deserialize)]
struct WifiArgs {
    ssid: String,
    passphrase: String,
    frequency: u16,
}

fn arg<T: for<'de> Deserialize<'de>>(args: &Value, name: &str) -> Result<T> {
    serde_json::from_value(args.get(name).cloned().unwrap_or(Value::Null))
        .with_context(|| format!("bad argument {name}"))
}

fn dispatch(method: &str, args: &Value) -> Result<Value> {
    match method {
        "start" => start(arg(args, "dataDir")?, arg(args, "name")?),
        "readTicket" => read_ticket(&arg::<String>(args, "ticket")?),
        "receive" => receive(arg(args, "destDir")?, arg(args, "journalDir")?),
        "receiveTickets" => receive_tickets(arg(args, "wifi")?),
        "answer" => Ok(json!({ "delivered": answer(arg(args, "request")?, arg(args, "accept")?) })),
        "disconnectReceiving" => with_receiver(arg(args, "session").ok().flatten(), |r| {
            r.receiver.disconnect()
        }),
        "stopReceiving" => stop_receiving(arg(args, "session").ok().flatten()),
        "connect" => connect(&arg::<String>(args, "ticket")?, arg(args, "directAddress")?),
        "queue" => queue_paths(arg(args, "paths")?, arg(args, "session").ok().flatten()),
        "disconnect" => with_sender(arg(args, "session").ok().flatten(), |s| {
            s.commands.send(Command::Disconnect).is_ok()
        }),
        "cancelBatch" => cancel_batch(
            arg(args, "batch")?,
            arg(args, "sending")?,
            arg(args, "session").ok().flatten(),
        ),
        "skipFile" => skip_file(
            arg(args, "batch")?,
            arg(args, "file")?,
            arg(args, "sending")?,
            arg(args, "session").ok().flatten(),
        ),
        _ => bail!("unknown command {method}"),
    }
}

/// Loads or creates this device's identity in `data_dir`. Safe to call again.
fn start(data_dir: String, name: String) -> Result<Value> {
    let _guard = lock_unpoisoned(&START_LOCK);
    if ENGINE.get().is_none() {
        let identity = Identity::load_or_create(&Path::new(&data_dir).join("identity.bin"))?;
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .thread_name("nearby")
            .build()?;
        let _ = ENGINE.set(Engine {
            identity,
            device_name: name,
            runtime,
            receiving: Mutex::new(None),
            sending: Mutex::new(None),
        });
    }
    Ok(json!({}))
}

fn read_ticket(text: &str) -> Result<Value> {
    let ticket = Ticket::decode(text.trim())?;
    Ok(json!({
        "name": ticket.name,
        "hasSecret": ticket.secret.is_some(),
        "wifi": ticket.wifi.map(|w| json!({ "ssid": w.ssid, "passphrase": w.passphrase, "frequency": w.frequency })),
    }))
}

/// Opens Receive: waits for one device to connect, then receives its batches until
/// either side disconnects.
fn receive(dest_dir: String, journal_dir: String) -> Result<Value> {
    let engine = engine()?;
    let _context = engine.runtime.enter();
    let session = NEXT_SESSION.fetch_add(1, Ordering::Relaxed);
    let options = ReceiveOptions {
        dir: dest_dir.into(),
        journal_dir: Some(journal_dir.into()),
        device_name: engine.device_name.clone(),
        allow_code_pairing: false,
    };
    let receiver = Arc::new(Receiver::bind(
        &engine.identity,
        SocketAddr::from(([0, 0, 0, 0], 0)),
        options,
    )?);
    let pending: Pending = Arc::default();
    let approve: Approver = {
        let pending = pending.clone();
        Arc::new(move |request: Request| {
            let (tx, rx) = oneshot::channel();
            let id = request.id;
            lock_unpoisoned(&pending).insert(id, tx);
            Out {
                text: Some(request.sender_name),
                code: request.code,
                request: Some(id),
                ..Out::new(session, "request")
            }
            .send();
            let guard = PendingGuard {
                pending: pending.clone(),
                id,
            };
            async move {
                let _guard = guard;
                rx.await.unwrap_or(false)
            }
            .boxed()
        })
    };
    let running = receiver.clone();
    let task = engine.runtime.spawn(drive(
        session,
        Arc::default(),
        move |stats, events| async move { running.run(approve, stats, Some(events)).await },
    ));
    let previous = lock_unpoisoned(&engine.receiving).replace(Receiving {
        session,
        receiver,
        pending,
        _task: AbortOnDrop(task),
    });
    drop(previous);
    Ok(json!({ "session": session }))
}

/// Tickets for the open Receive. Asked again once a Wi-Fi Direct group is up, so
/// the tickets carry its details.
fn receive_tickets(wifi: Option<WifiArgs>) -> Result<Value> {
    let receiving = lock_unpoisoned(&engine()?.receiving);
    let receiver = &receiving.as_ref().context("Receive is not open")?.receiver;
    let wifi = wifi.map(|w| WifiDirect {
        ssid: w.ssid,
        passphrase: w.passphrase,
        frequency: w.frequency,
    });
    Ok(json!({
        "ticket": Ticket { wifi: wifi.clone(), ..receiver.ticket() }.encode(),
        "tapTicket": Ticket { wifi, ..receiver.tap_ticket() }.encode(),
        "port": receiver.local_addr().port(),
    }))
}

fn answer(request: u64, accept: bool) -> bool {
    let Ok(engine) = engine() else { return false };
    let receiving = lock_unpoisoned(&engine.receiving);
    let Some(receiving) = receiving.as_ref() else {
        return false;
    };
    let answer = lock_unpoisoned(&receiving.pending).remove(&request);
    answer.is_some_and(|answer| answer.send(accept).is_ok())
}

fn with_receiver(expected_session: Option<u64>, action: impl FnOnce(&Receiving)) -> Result<Value> {
    if let Some(receiving) = lock_unpoisoned(&engine()?.receiving).as_ref() {
        if expected_session.is_none_or(|s| s == receiving.session) {
            action(receiving);
        }
    }
    Ok(json!({}))
}

fn with_sender(
    expected_session: Option<u64>,
    action: impl FnOnce(&Sending) -> bool,
) -> Result<Value> {
    let done = lock_unpoisoned(&engine()?.sending)
        .as_ref()
        .filter(|s| expected_session.is_none_or(|id| id == s.session))
        .is_some_and(action);
    Ok(json!({ "done": done }))
}

/// Closes Receive. A connected sender is told goodbye first; dropping everything at
/// once would look like a broken link and leave it reconnecting for minutes.
fn stop_receiving(expected_session: Option<u64>) -> Result<Value> {
    let engine = engine()?;
    let mut guard = lock_unpoisoned(&engine.receiving);
    let matches = guard
        .as_ref()
        .is_some_and(|r| expected_session.is_none_or(|s| s == r.session));
    if matches {
        if let Some(receiving) = guard.take() {
            receiving.receiver.disconnect();
            engine.runtime.spawn(async move {
                tokio::time::sleep(Duration::from_secs(3)).await;
                drop(receiving);
            });
        }
    }
    Ok(json!({}))
}

/// Connects to the receiver in `ticket` and keeps the connection, reconnecting when
/// the link drops, until `disconnect`. Only the receiver's address in the Wi-Fi
/// Direct group this device joined is used, never the addresses on a shared network.
fn connect(ticket: &str, direct_address: Option<String>) -> Result<Value> {
    let engine = engine()?;
    let ticket = Ticket::decode(ticket.trim())?;
    let ip: IpAddr = direct_address
        .context("there's no Wi-Fi Direct link to the receiver")?
        .parse()
        .context("the Wi-Fi Direct address isn't valid")?;
    let port = ticket
        .addrs
        .first()
        .context("the code has no addresses")?
        .port();
    let mut peer = Peer::from_ticket(&ticket);
    peer.link = TcpLink::new(vec![SocketAddr::new(ip, port)]);
    let session = NEXT_SESSION.fetch_add(1, Ordering::Relaxed);
    let options = SendOptions {
        device_name: engine.device_name.clone(),
        reconnect_for: RECONNECT_FOR,
        ..Default::default()
    };
    let (commands, queue) = mpsc::unbounded_channel();
    let stats: Arc<Stats> = Arc::default();
    let task = engine.runtime.spawn(drive(
        session,
        stats.clone(),
        move |stats, events| async move {
            connect_peer(
                &engine.identity,
                &peer,
                &options,
                queue,
                stats,
                Some(events),
            )
            .await
        },
    ));
    let previous = lock_unpoisoned(&engine.sending).replace(Sending {
        session,
        commands,
        stats,
        _task: AbortOnDrop(task),
    });
    drop(previous);
    Ok(json!({ "session": session }))
}

/// Opens queued files by their place in the selection, only when the engine reaches
/// each one, so huge selections never run into the open-file limit.
struct PathOpener(Vec<PathBuf>);

impl SourceOpener for PathOpener {
    fn open(&self, index: u32) -> std::io::Result<File> {
        let path = self.0.get(index as usize).ok_or_else(|| {
            std::io::Error::new(
                std::io::ErrorKind::NotFound,
                "source file index out of range",
            )
        })?;
        // Refuse symlinks and non-regular files (e.g. FIFOs) that may have replaced the path since walk().
        let sym_meta = fs::symlink_metadata(path)?;
        if sym_meta.file_type().is_symlink() || !sym_meta.is_file() {
            return Err(std::io::Error::new(
                std::io::ErrorKind::PermissionDenied,
                "refusing to open symlink or non-regular file",
            ));
        }
        let file = File::open(path)?;
        if !file.metadata()?.is_file() {
            return Err(std::io::Error::new(
                std::io::ErrorKind::PermissionDenied,
                "refusing to read non-regular file",
            ));
        }
        Ok(file)
    }
}

/// Queues files and folders on the open connection. Folders keep their name as the
/// top folder on the other side. Returns the batches the selection was cut into,
/// and how many items couldn't be read.
fn queue_paths(paths: Vec<String>, expected_session: Option<u64>) -> Result<Value> {
    let (files, sources, skipped) = walk(&paths);
    if files.is_empty() {
        bail!("there are no files to send");
    }
    let mut start = 0;
    let batches: Vec<Value> = plan_batches(&files, MAX_FILES_PER_BATCH)
        .into_iter()
        .map(|count| {
            let part = &files[start..start + count];
            start += count;
            json!({
                "files": count,
                "bytes": part.iter().map(|f| f.size).sum::<u64>(),
                "listed": listed(part.iter().map(|f| (f.path.as_str(), f.size))),
            })
        })
        .collect();
    let set = FileSet::Opened {
        files,
        opener: Arc::new(PathOpener(sources)),
    };
    let sending = lock_unpoisoned(&engine()?.sending);
    let sending = sending.as_ref().context("not connected")?;
    if let Some(expected) = expected_session {
        if sending.session != expected {
            bail!("the connection has ended");
        }
    }
    sending
        .commands
        .send(Command::Send(set))
        .ok()
        .context("the connection has ended")?;
    Ok(json!({ "batches": batches, "skipped": skipped }))
}

/// Every file under `paths`, depth first and in name order, without following links.
fn walk(paths: &[String]) -> (Vec<FileEntry>, Vec<PathBuf>, u64) {
    let mut files = Vec::new();
    let mut sources = Vec::new();
    let mut skipped = 0;
    for path in paths {
        let path = PathBuf::from(path);
        let Some(name) = path.file_name().map(|n| n.to_string_lossy().into_owned()) else {
            skipped += 1;
            continue;
        };
        let mut stack = vec![(path, name)];
        while let Some((path, rel)) = stack.pop() {
            let Ok(meta) = fs::symlink_metadata(&path) else {
                skipped += 1;
                continue;
            };
            if meta.is_file() {
                let modified = meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(UNIX_EPOCH).ok());
                files.push(FileEntry {
                    path: rel,
                    size: meta.len(),
                    modified: modified.map(|d| d.as_millis() as u64),
                });
                sources.push(path);
            } else if meta.is_dir() {
                let Ok(entries) = fs::read_dir(&path) else {
                    skipped += 1;
                    continue;
                };
                let mut entries: Vec<_> = entries.filter_map(Result::ok).collect();
                entries.sort_by_key(|e| std::cmp::Reverse(e.file_name()));
                for entry in entries {
                    stack.push((
                        entry.path(),
                        format!("{rel}/{}", entry.file_name().to_string_lossy()),
                    ));
                }
            } else {
                // Symlinks, FIFOs, sockets, device nodes are not sent.
                skipped += 1;
            }
        }
    }
    (files, sources, skipped)
}

fn cancel_batch(batch: u32, sending: bool, expected_session: Option<u64>) -> Result<Value> {
    if sending {
        return with_sender(expected_session, |s| {
            s.commands.send(Command::CancelBatch(batch)).is_ok()
        });
    }
    let done = lock_unpoisoned(&engine()?.receiving)
        .as_ref()
        .filter(|r| expected_session.is_none_or(|id| id == r.session))
        .map(|r| r.receiver.cancel_batch(batch))
        .is_some();
    Ok(json!({ "done": done }))
}

fn skip_file(batch: u32, file: u32, sending: bool, expected_session: Option<u64>) -> Result<Value> {
    if sending {
        return with_sender(expected_session, |s| {
            s.stats.peer_version() >= SKIP_VERSION
                && s.commands.send(Command::SkipFile { batch, file }).is_ok()
        });
    }
    let done = lock_unpoisoned(&engine()?.receiving)
        .as_ref()
        .filter(|r| expected_session.is_none_or(|id| id == r.session))
        .is_some_and(|r| r.receiver.skip_file(batch, file));
    Ok(json!({ "done": done }))
}

/// Runs a connection and queues its events, with progress throttled to
/// `PROGRESS_INTERVAL` and a final `disconnected` or `failed`.
async fn drive<W, F>(session: u64, stats: Arc<Stats>, work: W)
where
    W: FnOnce(Arc<Stats>, EventSender) -> F,
    F: Future<Output = Result<Summary>>,
{
    let (events_tx, mut events_rx) = mpsc::unbounded_channel();
    let work = work(stats.clone(), events_tx);
    tokio::pin!(work);
    let mut tick = tokio::time::interval(PROGRESS_INTERVAL);
    let mut last = None;
    let result = loop {
        tokio::select! {
            result = &mut work => break result,
            Some(event) = events_rx.recv() => forward(session, event),
            _ = tick.tick() => {
                let progress = stats.snapshot();
                if last != Some(progress) {
                    last = Some(progress);
                    Out::new(session, "progress").progress(progress).send();
                }
            }
        }
    };
    while let Ok(event) = events_rx.try_recv() {
        forward(session, event);
    }
    match result {
        Ok(total) => Out {
            done_files: total.files,
            done_bytes: total.bytes,
            ..Out::new(session, "disconnected")
        }
        .send(),
        Err(e) => Out {
            text: Some(format!("{e:#}")),
            failure: Some(failure_name(core_kind::classify(&e))),
            ..Out::new(session, "failed")
        }
        .send(),
    }
}

fn forward(session: u64, event: Event) {
    let out = match event {
        Event::Connected { peer, route } => Out {
            text: Some(peer),
            route: Some(route).filter(|r| !r.is_empty()),
            ..Out::new(session, "connected")
        },
        Event::Code { code } => Out {
            code: Some(code),
            ..Out::new(session, "code")
        },
        Event::Waiting => Out::new(session, "waiting"),
        Event::Started {
            batch,
            files,
            bytes,
        }
        | Event::Incoming {
            batch,
            files,
            bytes,
        } => Out::batch(session, "started", batch, files, bytes),
        Event::Completed { batch, summary } => {
            Out::batch(session, "completed", batch, summary.files, summary.bytes)
        }
        Event::BatchFailed {
            batch,
            reason,
            kind,
        } => Out {
            text: Some(reason),
            failure: Some(failure_name(kind)),
            ..Out::batch(session, "batchFailed", batch, 0, 0)
        },
        Event::ConnectionLost { reason, kind } => Out {
            text: Some(reason),
            failure: Some(failure_name(kind)),
            ..Out::new(session, "connectionLost")
        },
        Event::PeerLeft => Out::new(session, "peerLeft"),
        Event::RequestWithdrawn { id } => Out {
            request: Some(id),
            ..Out::new(session, "requestWithdrawn")
        },
        Event::Listing { batch, files } => {
            let bytes = files.iter().map(|(_, size)| size).sum();
            let first = files
                .first()
                .map(|(path, _)| path.split('/').next().unwrap_or(path).to_owned());
            Out {
                text: first,
                files: listed(files.iter().map(|(path, size)| (path.as_str(), *size))),
                ..Out::batch(session, "listing", batch, files.len() as u64, bytes)
            }
        }
        Event::Files {
            batch,
            active,
            finished,
            skipped,
        } => Out {
            batch: Some(batch),
            active,
            finished,
            skipped,
            ..Out::new(session, "files")
        },
        // Log lines aren't shown.
        Event::Note { .. } => return,
    };
    out.send();
}

fn to_jstring(env: &mut JNIEnv, text: &str) -> jstring {
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(_) => {
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            std::ptr::null_mut()
        }
    }
}

/// `call(method, argsJson): String`, always a JSON object.
#[no_mangle]
pub extern "system" fn Java_app_aetherfiles_core_nearby_NearbyNative_call<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    method: JString<'local>,
    args: JString<'local>,
) -> jstring {
    let method: String = env.get_string(&method).map(Into::into).unwrap_or_else(|_| {
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
        String::new()
    });
    let args: String = env.get_string(&args).map(Into::into).unwrap_or_else(|_| {
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
        String::new()
    });
    let result = catch_unwind(AssertUnwindSafe(|| {
        let args: Value = serde_json::from_str(&args).unwrap_or(Value::Null);
        dispatch(&method, &args)
    }));
    let value = match result {
        Ok(Ok(value)) => value,
        Ok(Err(e)) => json!({ "error": format!("{e:#}") }),
        Err(_) => json!({ "error": format!("the engine stopped unexpectedly in {method}") }),
    };
    to_jstring(&mut env, &value.to_string())
}

/// `nextEvent(): String`: blocks until the next event and returns it as JSON.
#[no_mangle]
pub extern "system" fn Java_app_aetherfiles_core_nearby_NearbyNative_nextEvent<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    let next = catch_unwind(AssertUnwindSafe(|| {
        lock_unpoisoned(&queue().rx).recv().ok()
    }))
    .ok()
    .flatten();
    match next {
        Some(text) => to_jstring(&mut env, &text),
        None => std::ptr::null_mut(),
    }
}
