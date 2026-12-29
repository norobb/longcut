//! C shell for the iPhone app, the twin of `jni/`. Header: `include/longcut.h`.

use longcut_core::engine::Engine;
use std::collections::BTreeMap;
use std::ffi::{CStr, CString, c_char};
use std::sync::{Arc, Mutex, MutexGuard};

/// More nodes the phone cannot manage in reasonable time.
const MAX_NODES: usize = 8_000_000;

/// Open engines by number, so that a stale handle hits nothing instead of freed memory.
static OPEN: Mutex<(i64, BTreeMap<i64, Arc<Engine>>)> = Mutex::new((0, BTreeMap::new()));

fn open_engines() -> MutexGuard<'static, (i64, BTreeMap<i64, Arc<Engine>>)> {
    OPEN.lock().unwrap_or_else(|e| e.into_inner())
}

/// # Safety
/// `root` is null or a NUL-terminated string.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn longcut_open(root: *const c_char) -> i64 {
    if root.is_null() {
        return 0;
    }
    let Ok(root) = unsafe { CStr::from_ptr(root) }.to_str() else {
        return 0;
    };
    let Ok(engine) = std::panic::catch_unwind(|| Engine::open(root.into(), MAX_NODES)) else {
        return 0;
    };
    register(engine)
}

fn register(engine: Engine) -> i64 {
    let mut open = open_engines();
    open.0 += 1;
    let handle = open.0;
    open.1.insert(handle, Arc::new(engine));
    handle
}

/// Open a transient engine for a single corridor. Never install it alongside
/// downloaded regions, which also supply search and guidance metadata.
///
/// # Safety
/// `ptr` points to `len` readable bytes for the duration of this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn longcut_open_cells(ptr: *const u8, len: usize) -> i64 {
    if ptr.is_null() || !(4..=96_000_000).contains(&len) {
        return 0;
    }
    let bytes = unsafe { std::slice::from_raw_parts(ptr, len) };
    // Only RD5. The native format is for trusted, locally packed files.
    if bytes[0] != 0 || bytes[3] > 3 {
        return 0;
    }
    std::panic::catch_unwind(|| {
        let Ok(graph) = longcut_cells::build(bytes) else {
            return 0;
        };
        let engine = Engine::new(MAX_NODES);
        engine.install_graph(graph, None);
        register(engine)
    })
    .unwrap_or(0)
}

/// Check a MicroCache2 record including its four-byte trailer.
///
/// # Safety
/// `ptr` points to `len` readable bytes for the duration of this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn longcut_valid_cell(ptr: *const u8, len: usize) -> i32 {
    if ptr.is_null() || !(5..=2_097_152).contains(&len) {
        return 0;
    }
    let bytes = unsafe { std::slice::from_raw_parts(ptr, len) };
    let (body, trailer) = bytes.split_at(len - 4);
    i32::from((!crc32fast::hash(body) ^ 2).to_be_bytes() == trailer)
}

/// # Safety
/// `request` is null or a NUL-terminated string.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn longcut_call(handle: i64, request: *const c_char) -> *mut c_char {
    // The copy keeps the engine alive if `close` arrives in the meantime.
    let engine = open_engines().1.get(&handle).cloned();
    let (Some(engine), false) = (engine, request.is_null()) else {
        return std::ptr::null_mut();
    };
    let request = unsafe { CStr::from_ptr(request) }.to_bytes();
    // `Engine::call` catches panics itself; JSON never holds a NUL byte.
    CString::new(engine.call(request)).map_or(std::ptr::null_mut(), CString::into_raw)
}

/// # Safety
/// `reply` is null or came from [`longcut_call`] and was not freed before.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn longcut_free(reply: *mut c_char) {
    if !reply.is_null() {
        drop(unsafe { CString::from_raw(reply) });
    }
}

#[unsafe(no_mangle)]
pub extern "C" fn longcut_close(handle: i64) {
    // Release the lock first, then free.
    let gone = open_engines().1.remove(&handle);
    drop(gone);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opens_the_test_region_and_answers_until_closed() {
        let ask = |h, req: &str| {
            let req = CString::new(req).unwrap();
            let reply = unsafe { longcut_call(h, req.as_ptr()) };
            (!reply.is_null()).then(|| {
                let text = unsafe { CStr::from_ptr(reply) }
                    .to_str()
                    .unwrap()
                    .to_owned();
                unsafe { longcut_free(reply) };
                text
            })
        };
        let root = CString::new(concat!(env!("CARGO_MANIFEST_DIR"), "/../web/data")).unwrap();
        let h = unsafe { longcut_open(root.as_ptr()) };
        assert!(h > 0);
        assert!(ask(h, r#"{"m":"regions"}"#).unwrap().contains("new-york"));
        assert!(ask(h + 1, r#"{"m":"regions"}"#).is_none());
        longcut_close(h);
        assert!(ask(h, r#"{"m":"regions"}"#).is_none());
        assert_eq!(unsafe { longcut_open(std::ptr::null()) }, 0);
    }
}
