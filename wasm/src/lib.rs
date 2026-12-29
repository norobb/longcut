use longcut_core::engine::Engine;
#[cfg(target_arch = "wasm32")]
use std::alloc::dealloc as raw_dealloc;
use std::{
    alloc::{Layout, alloc as raw_alloc, handle_alloc_error},
    slice,
    sync::OnceLock,
};

const MAX_NODES: usize = 8_000_000;
static ENGINE: OnceLock<Engine> = OnceLock::new();

fn engine() -> &'static Engine {
    ENGINE.get_or_init(|| Engine::new(MAX_NODES))
}

unsafe fn input<'a>(ptr: *const u8, len: usize) -> &'a [u8] {
    if len == 0 {
        &[]
    } else {
        unsafe { slice::from_raw_parts(ptr, len) }
    }
}

/// Reserves a buffer in linear memory for JavaScript.
#[unsafe(no_mangle)]
pub extern "C" fn alloc(len: usize) -> *mut u8 {
    let Ok(layout) = Layout::array::<u8>(len.max(1)) else {
        return std::ptr::null_mut();
    };
    let ptr = unsafe { raw_alloc(layout) };
    if ptr.is_null() {
        handle_alloc_error(layout);
    }
    ptr
}

/// Frees a buffer reserved with `alloc` or `call`.
#[cfg(target_arch = "wasm32")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn free(ptr: *mut u8, len: usize) {
    if !ptr.is_null() {
        // SAFETY: the caller passes exactly the pointer and length of a buffer that was handed out.
        if let Ok(layout) = Layout::array::<u8>(len.max(1)) {
            unsafe { raw_dealloc(ptr, layout) };
        }
    }
}

/// Checks and loads a region. Returns 0 on success, else -1.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn add_region(
    id_ptr: *const u8,
    id_len: usize,
    graph_ptr: *const u8,
    graph_len: usize,
    search_ptr: *const u8,
    search_len: usize,
) -> i32 {
    let Ok((id, graph, search)) = (|| {
        let id = std::str::from_utf8(unsafe { input(id_ptr, id_len) })?;
        Ok::<_, std::str::Utf8Error>((id, unsafe { input(graph_ptr, graph_len) }, unsafe {
            input(search_ptr, search_len)
        }))
    })() else {
        return -1;
    };
    engine().add_region(id, graph, search).map_or(-1, |_| 0)
}

/// Calls the JSON interface. Returns: length in the upper 32, pointer in the lower 32 bits.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn call(req_ptr: *const u8, req_len: usize) -> u64 {
    let out = engine().call(unsafe { input(req_ptr, req_len) });
    let len = out.len();
    let ptr = alloc(len);
    if !ptr.is_null() {
        unsafe { std::ptr::copy_nonoverlapping(out.as_ptr(), ptr, len) };
    }
    let ptr = ptr as u32;
    let len = len as u32;
    ((len as u64) << 32) | ptr as u64
}

/// Replace the previous route corridor. All topology, costs and path finding stay in Wasm.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn set_cells(ptr: *const u8, len: usize) -> i32 {
    match longcut_cells::build(unsafe { input(ptr, len) }) {
        Ok(graph) => {
            engine().install_graph(graph, None);
            0
        }
        Err(()) => -1,
    }
}
