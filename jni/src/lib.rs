//! JNI shell for `io.github.norobb.longcut.core.Native`. The contract is in docs/ARCHITECTURE.md.

use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jbyteArray, jlong};
use longcut_core::engine::Engine;
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex, MutexGuard};

/// Bound the work for both installed and temporary graphs.
const MAX_NODES: usize = 8_000_000;

/// Open engines by number. Java can send any number: unknown and already closed
/// handles then hit nothing instead of foreign memory. Numbers are never handed out again.
static OPEN: Mutex<(jlong, BTreeMap<jlong, Arc<Engine>>)> = Mutex::new((0, BTreeMap::new()));

fn open_engines() -> MutexGuard<'static, (jlong, BTreeMap<jlong, Arc<Engine>>)> {
    OPEN.lock().unwrap_or_else(|e| e.into_inner())
}
fn register(e: Engine) -> jlong {
    let mut open = open_engines();
    open.0 += 1;
    let handle = open.0;
    open.1.insert(handle, Arc::new(e));
    handle
}
/// The copy keeps the engine alive if `close` arrives in the meantime.
fn engine(handle: jlong) -> Option<Arc<Engine>> {
    open_engines().1.get(&handle).cloned()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_norobb_longcut_core_Native_open(
    mut env: JNIEnv,
    _: JClass,
    root: JString,
) -> jlong {
    let Ok(root) = env.get_string(&root) else {
        return 0;
    };
    let root = String::from(root).into();
    match std::panic::catch_unwind(|| Engine::open(root, MAX_NODES)) {
        Ok(e) => register(e),
        Err(_) => 0,
    }
}

/// Keep temporary graphs separate from installed maps and navigation state.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_norobb_longcut_core_Native_openCells(
    env: JNIEnv,
    _: JClass,
    packet: JByteArray,
) -> jlong {
    if !matches!(env.get_array_length(&packet), Ok(4..=96_000_000)) {
        return 0;
    }
    let Ok(bytes) = env.convert_byte_array(&packet) else {
        return 0;
    };
    // Only RD5. Native-format packets require trusted, locally packed files.
    if bytes[0] != 0 || bytes[3] > 3 {
        return 0;
    }
    std::panic::catch_unwind(|| {
        let Ok(graph) = longcut_cells::build(&bytes) else {
            return 0;
        };
        let engine = Engine::new(MAX_NODES);
        engine.install_graph(graph, None);
        register(engine)
    })
    .unwrap_or(0)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_norobb_longcut_core_Native_call(
    env: JNIEnv,
    _: JClass,
    handle: jlong,
    req: JByteArray,
) -> jbyteArray {
    let null = std::ptr::null_mut();
    let Some(engine) = engine(handle) else {
        return null;
    };
    let Ok(req) = env.convert_byte_array(&req) else {
        return null;
    };
    env.byte_array_from_slice(&engine.call(&req))
        .map_or(null, |a| a.into_raw())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_norobb_longcut_core_Native_close(
    _: JNIEnv,
    _: JClass,
    handle: jlong,
) {
    // Release the lock first, then free.
    let gone = open_engines().1.remove(&handle);
    drop(gone);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn made_up_and_stale_handles_find_nothing() {
        let a = register(Engine::new(1));
        for h in [0, 1 + a, -1, jlong::MAX, jlong::MIN] {
            assert!(engine(h).is_none(), "{h}");
        }
        let held = engine(a).expect("just opened");
        open_engines().1.remove(&a);
        assert!(engine(a).is_none() && register(Engine::new(1)) != a);
        assert!(!held.call(br#"{"m":"regions"}"#).is_empty());
    }
}
