//! The simulated older host in front of a fake host: what the layer sees through it.

use std::ffi::c_void;
use std::mem::offset_of;
use std::sync::OnceLock;

use soulshale_abi::{self as abi, Status, blocks, data, items, status};

use super::{Profile, wrap_with};

#[test]
fn profile_filters_listed_registries_only() {
    let p = Profile::parse(
        "# x\ngame 1.21.11 4671 774\ntable soulshale.events 24 40\n\
         entry minecraft:block minecraft:stone\n",
    )
    .expect("profile");
    assert_eq!((p.minecraft.as_str(), p.protocol), ("1.21.11", 774));
    assert_eq!(p.tables.get("soulshale.events"), Some(&(24, 40)));
    assert!(p.knows("minecraft:block", "stone"));
    assert!(p.knows("minecraft:block", "minecraft:stone"));
    assert!(!p.knows("minecraft:block", "minecraft:pale_oak_log"));
    assert!(p.knows("minecraft:entity_type", "minecraft:anything"));
    assert!(Profile::parse("entry a b\n").is_err());
}

const EVENTS: &str = "soulshale.events";

/// The fake host's tables: (name, minor, words).
struct Fake {
    root: Box<[u64]>,
    tables: Vec<(&'static str, u16, Box<[u64]>)>,
}

static FAKE: OnceLock<Fake> = OnceLock::new();

extern "C" fn other() -> Status {
    status::ERROR
}

/// A table of `size` bytes whose slots all hold `other`, with `fns` (offset, function) set.
fn table(size: usize, minor: u16, fns: &[(usize, usize)]) -> Box<[u64]> {
    let mut words = vec![other as *const () as u64; size.div_ceil(8)].into_boxed_slice();
    words[0] = size as u64 | (1u64 << 32) | (u64::from(minor) << 48);
    for &(offset, f) in fns {
        words[offset / 8] = f as u64;
    }
    words
}

fn fake() -> &'static Fake {
    FAKE.get_or_init(|| {
        let root = table(
            size_of::<abi::HostRoot>(),
            3,
            &[
                (
                    offset_of!(abi::HostRoot, interface),
                    interface as *const () as usize,
                ),
                (
                    offset_of!(abi::HostRoot, last_error),
                    last_error as *const () as usize,
                ),
            ],
        );
        let data = table(
            size_of::<data::Data>(),
            8,
            &[
                (offset_of!(data::Data, game), game as *const () as usize),
                (
                    offset_of!(data::Data, registry_entries),
                    entries as *const () as usize,
                ),
                (
                    offset_of!(data::Data, key_name),
                    key_name as *const () as usize,
                ),
            ],
        );
        let blocks = table(
            size_of::<blocks::Blocks>(),
            9,
            &[(
                offset_of!(blocks::Blocks, parse_state),
                parse_state as *const () as usize,
            )],
        );
        let items = table(
            size_of::<items::Items>(),
            1,
            &[
                (
                    offset_of!(items::Items, create),
                    create as *const () as usize,
                ),
                (
                    offset_of!(items::Items, component),
                    component as *const () as usize,
                ),
            ],
        );
        Fake {
            root,
            tables: vec![
                (data::Data::NAME, 8, data),
                (blocks::Blocks::NAME, 9, blocks),
                (items::Items::NAME, 1, items),
                (EVENTS, 29, table(56, 29, &[])),
            ],
        }
    })
}

fn text(s: &abi::Str) -> String {
    super::text(s).to_owned()
}

unsafe extern "C" fn interface(
    _plugin: abi::PluginId,
    name: abi::Str,
    _major: u16,
    min_minor: u16,
    minor_out: *mut u16,
) -> *const c_void {
    let name = text(&name);
    for (n, minor, words) in &fake().tables {
        if *n == name && min_minor <= *minor {
            // SAFETY: the test passes a valid out pointer or null.
            if let Some(out) = unsafe { minor_out.as_mut() } {
                *out = *minor;
            }
            return words.as_ptr().cast();
        }
    }
    std::ptr::null()
}

fn write(out: *mut abi::StrBuf, text: &str) -> Status {
    // SAFETY: the caller passes a valid buffer.
    let buf = unsafe { &mut *out };
    buf.len = text.len();
    if buf.cap < text.len() {
        return status::BUFFER_TOO_SMALL;
    }
    // SAFETY: the buffer holds `cap` bytes.
    unsafe { std::ptr::copy_nonoverlapping(text.as_ptr(), buf.ptr, text.len()) };
    status::OK
}

unsafe extern "C" fn last_error(out: *mut abi::StrBuf) -> Status {
    write(out, "host error")
}

unsafe extern "C" fn key_name(
    _plugin: abi::PluginId,
    key: abi::Key,
    out: *mut abi::StrBuf,
) -> Status {
    write(
        out,
        if key == 1 {
            "minecraft:stone"
        } else {
            "minecraft:pale_oak_log"
        },
    )
}

unsafe extern "C" fn game(
    _plugin: abi::PluginId,
    out: *const abi::ListSink<data::GameInfo>,
) -> Status {
    let info = data::GameInfo {
        size: u32::try_from(size_of::<data::GameInfo>()).expect("size"),
        data_version: 5136,
        protocol: 778,
        minecraft: abi::Str::new("26.4"),
        brand: abi::Str::new("Fake"),
        version: abi::Str::new("1"),
    };
    // SAFETY: the caller's sink.
    unsafe { ((*out).push)((*out).state, &raw const info) };
    status::OK
}

unsafe extern "C" fn entries(
    _plugin: abi::PluginId,
    _registry: abi::Str,
    out: *const abi::ListSink<abi::Str>,
) -> Status {
    for e in ["minecraft:stone", "minecraft:pale_oak_log"] {
        let s = abi::Str::new(e);
        // SAFETY: the caller's sink.
        unsafe { ((*out).push)((*out).state, &raw const s) };
    }
    status::OK
}

unsafe extern "C" fn parse_state(
    _plugin: abi::PluginId,
    _text: abi::Str,
    out: *mut abi::BlockState,
) -> Status {
    // SAFETY: the caller's out pointer.
    unsafe { *out = 1 };
    status::OK
}

unsafe extern "C" fn create(
    _plugin: abi::PluginId,
    _kind: abi::Key,
    _count: u32,
    out: *mut abi::ItemStack,
) -> Status {
    // SAFETY: the caller's out pointer.
    unsafe { *out = 7 };
    status::OK
}

unsafe extern "C" fn component(
    _plugin: abi::PluginId,
    _stack: abi::ItemStack,
    _name: abi::Str,
    out: *mut abi::StrBuf,
) -> Status {
    write(out, "{}")
}

unsafe extern "C" fn collect<T>(state: *mut c_void, item: *const T) {
    // SAFETY: the test's vector and the pushed element.
    unsafe { (*state.cast::<Vec<T>>()).push(std::ptr::read(item)) };
}

fn list<T>(call: impl FnOnce(*const abi::ListSink<T>) -> Status) -> Vec<T> {
    let mut out: Vec<T> = Vec::new();
    let sink = abi::ListSink {
        size: 24,
        state: (&raw mut out).cast(),
        push: collect::<T>,
    };
    assert_eq!(call(&raw const sink), status::OK);
    out
}

fn last(root: &abi::HostRoot) -> String {
    let mut buf = vec![0u8; 256];
    let mut out = abi::StrBuf {
        ptr: buf.as_mut_ptr(),
        cap: buf.len(),
        len: 0,
    };
    // SAFETY: a valid buffer.
    assert_eq!(unsafe { (root.last_error)(&raw mut out) }, status::OK);
    buf.truncate(out.len);
    String::from_utf8(buf).expect("utf-8")
}

/// The table of `name` through the filtered root, with the minor it reports.
fn lookup<T>(root: &abi::HostRoot, name: &str, min_minor: u16) -> Option<(&'static T, u16)> {
    let mut found = 0u16;
    // SAFETY: valid arguments; the fake host's tables live as long as the test.
    let t = unsafe { (root.interface)(1, abi::Str::new(name), 1, min_minor, &raw mut found) };
    // SAFETY: the filter hands out a table of this interface or null.
    unsafe { t.cast::<T>().as_ref() }.map(|t| (t, found))
}

#[test]
fn older_host_filters_what_the_layer_sees() {
    let path =
        std::env::temp_dir().join(format!("openbukkit-older-host-{}.txt", std::process::id()));
    std::fs::write(
        &path,
        "game 1.21.11 4671 774\ntable soulshale.events 24 40\n\
         entry minecraft:block minecraft:stone\nentry minecraft:item minecraft:stone\n\
         entry minecraft:data_component_type minecraft:custom_name\n",
    )
    .expect("profile");
    let root = wrap_with(fake().root.as_ptr().cast(), 1, &path).expect("wrap");
    std::fs::remove_file(&path).ok();
    // SAFETY: the filter's root table lives as long as the process.
    let root = unsafe { &*root };

    // An interface at an older minor: its table ends where that minor ended.
    let (events, minor) = lookup::<[u32; 2]>(root, EVENTS, 0).expect("events");
    assert_eq!((minor, events[0], events[1] >> 16), (24, 40, 24));
    assert!(lookup::<u32>(root, EVENTS, 25).is_none());

    // The version it reports.
    let (data, _) = lookup::<data::Data>(root, data::Data::NAME, 0).expect("data");
    // SAFETY: the filtered table's function with a valid sink.
    let game = list(|sink| unsafe { (data.game)(1, sink) });
    assert_eq!(game.len(), 1);
    let g = &game[0];
    assert_eq!(
        (text(&g.minecraft), g.protocol, g.data_version),
        ("1.21.11".to_owned(), 774, 4671)
    );
    assert_eq!(text(&g.brand), "Fake");

    // Registry entries, blocks, items and components it lacks.
    // SAFETY: as above.
    let blocks =
        list(|sink| unsafe { (data.registry_entries)(1, abi::Str::new("minecraft:block"), sink) });
    assert_eq!(
        blocks.iter().map(text).collect::<Vec<_>>(),
        ["minecraft:stone"]
    );
    let (b, _) = lookup::<blocks::Blocks>(root, blocks::Blocks::NAME, 0).expect("blocks");
    let mut state = 0;
    // SAFETY: valid arguments.
    let st = unsafe {
        (b.parse_state)(
            1,
            abi::Str::new("minecraft:pale_oak_log[axis=y]"),
            &raw mut state,
        )
    };
    assert_eq!(st, status::INVALID_ARGUMENT);
    assert!(last(root).contains("pale_oak_log"));
    assert_eq!(last(root), "host error");
    // SAFETY: valid arguments.
    let st = unsafe { (b.parse_state)(1, abi::Str::new("stone"), &raw mut state) };
    assert_eq!(st, status::OK);
    let (it, _) = lookup::<items::Items>(root, items::Items::NAME, 0).expect("items");
    let mut stack = 0;
    // SAFETY: valid arguments.
    let st = unsafe { (it.create)(1, 2, 1, &raw mut stack) };
    assert_eq!(st, status::NOT_FOUND);
    // SAFETY: valid arguments.
    assert_eq!(unsafe { (it.create)(1, 1, 1, &raw mut stack) }, status::OK);
    let mut buf = [0u8; 16];
    let mut out = abi::StrBuf {
        ptr: buf.as_mut_ptr(),
        cap: buf.len(),
        len: 0,
    };
    // SAFETY: valid arguments.
    let known =
        unsafe { (it.component)(1, 7, abi::Str::new("minecraft:custom_name"), &raw mut out) };
    // SAFETY: valid arguments.
    let unknown =
        unsafe { (it.component)(1, 7, abi::Str::new("minecraft:new_thing"), &raw mut out) };
    assert_eq!((known, unknown), (status::OK, status::NOT_FOUND));
}
