//! A simulated older host, for tests: with `OPENBUKKIT_OLDER_HOST=<profile>` the layer sees the
//! server through a filter that makes it look like a host of an older Minecraft version.
//!
//! The profile (written by `scripts/OlderHost.java`) names the Minecraft version, data version and
//! protocol `data.game` reports, the interfaces the host offers only at an older minor (their
//! tables end where that minor ended) and the entries of the registries it lists: registry entries,
//! tags, block states, item types and data components outside those lists are unknown to the
//! filtered host. Everything else reaches the real host unchanged. Without the variable nothing
//! of this module runs.

use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::ffi::c_void;
use std::mem::offset_of;
use std::sync::{Mutex, OnceLock};

use soulshale_abi::{self as abi, Status, blocks, data, items, status};

/// The environment variable that names the profile.
const VARIABLE: &str = "OPENBUKKIT_OLDER_HOST";

const BLOCK: &str = "minecraft:block";
const ITEM: &str = "minecraft:item";
const COMPONENT: &str = "minecraft:data_component_type";

/// What the simulated host reports and knows.
#[derive(Debug, Default)]
struct Profile {
    minecraft: String,
    data_version: i32,
    protocol: i32,
    /// Interface name → (minor, table size in bytes).
    tables: HashMap<String, (u16, u32)>,
    /// Registry → its entries; registries not listed are not filtered.
    entries: HashMap<String, HashSet<String>>,
}

impl Profile {
    fn parse(text: &str) -> Result<Profile, String> {
        let mut p = Profile::default();
        for (n, line) in text.lines().enumerate() {
            let line = line.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let f: Vec<&str> = line.split_whitespace().collect();
            let bad = || format!("line {}: {line:?}", n + 1);
            match f.as_slice() {
                ["game", minecraft, data_version, protocol] => {
                    (*minecraft).clone_into(&mut p.minecraft);
                    p.data_version = data_version.parse().map_err(|_| bad())?;
                    p.protocol = protocol.parse().map_err(|_| bad())?;
                }
                ["table", name, minor, size] => {
                    let minor = minor.parse().map_err(|_| bad())?;
                    let size = size.parse().map_err(|_| bad())?;
                    p.tables.insert((*name).to_owned(), (minor, size));
                }
                ["entry", registry, entry] => {
                    p.entries
                        .entry(normalize(registry))
                        .or_default()
                        .insert(normalize(entry));
                }
                _ => return Err(bad()),
            }
        }
        if p.minecraft.is_empty() {
            return Err("no game line".to_owned());
        }
        Ok(p)
    }

    /// Whether the host knows `entry` of `registry` (registries the profile does not list: yes).
    fn knows(&self, registry: &str, entry: &str) -> bool {
        self.entries
            .get(registry)
            .is_none_or(|set| set.contains(&normalize(entry)))
    }
}

/// `minecraft:` in front of a name without a namespace.
fn normalize(name: &str) -> String {
    if name.contains(':') {
        name.to_owned()
    } else {
        format!("minecraft:{name}")
    }
}

/// The filter's state: the profile, the real root table and the tables handed out.
#[derive(Debug)]
struct State {
    profile: Profile,
    root: &'static abi::HostRoot,
    /// The real tables of the filtered interfaces, by name.
    real: Mutex<HashMap<&'static str, usize>>,
    /// The tables handed out, by interface name (each made once).
    handed: Mutex<HashMap<String, usize>>,
}

static STATE: OnceLock<State> = OnceLock::new();

thread_local! {
    /// The message of this thread's last call the filter refused, for `last_error`.
    static ERROR: RefCell<Option<String>> = const { RefCell::new(None) };
}

/// The root table the layer uses: the host's own, or with `OPENBUKKIT_OLDER_HOST` the filter in
/// front of it (made once; a later `load` gets the same).
pub(crate) fn wrap(
    host: *const abi::HostRoot,
    plugin: abi::PluginId,
) -> Result<*const abi::HostRoot, String> {
    match std::env::var_os(VARIABLE).filter(|p| !p.is_empty()) {
        Some(path) => wrap_with(host, plugin, std::path::Path::new(&path)),
        None => Ok(host),
    }
}

/// [`wrap`] with the profile at `path`.
fn wrap_with(
    host: *const abi::HostRoot,
    plugin: abi::PluginId,
    path: &std::path::Path,
) -> Result<*const abi::HostRoot, String> {
    if let Some(state) = STATE.get() {
        return Ok(state.wrapped_root());
    }
    let text = std::fs::read_to_string(path)
        .map_err(|e| format!("{VARIABLE}: cannot read {}: {e}", path.display()))?;
    let profile = Profile::parse(&text).map_err(|e| format!("{VARIABLE}: {e}"))?;
    // SAFETY: the host passes a valid root table that outlives the plugin.
    let root = unsafe { host.as_ref() }.ok_or("no host table")?;
    crate::log(
        plugin,
        abi::log_level::WARN,
        &format!(
            "simulated older host ({VARIABLE}, for tests): Minecraft {} (protocol {}), {} \
             interfaces at an older minor, {} registries filtered",
            profile.minecraft,
            profile.protocol,
            profile.tables.len(),
            profile.entries.len()
        ),
    );
    let state = STATE.get_or_init(|| State {
        profile,
        root,
        real: Mutex::new(HashMap::new()),
        handed: Mutex::new(HashMap::new()),
    });
    Ok(state.wrapped_root())
}

fn state() -> &'static State {
    // The filtered functions are only reachable through `wrap`, which sets it.
    STATE.get().unwrap_or_else(|| std::process::abort())
}

impl State {
    fn wrapped_root(&'static self) -> *const abi::HostRoot {
        let replace = [
            (
                offset_of!(abi::HostRoot, interface),
                interface as *const () as usize,
            ),
            (
                offset_of!(abi::HostRoot, last_error),
                last_error as *const () as usize,
            ),
        ];
        self.handed("", std::ptr::from_ref(self.root).cast(), None, &replace)
            .cast()
    }

    /// The real table of a filtered interface (its functions the filter calls).
    fn real<T>(&self, name: &'static str) -> &'static T {
        let real = self
            .real
            .lock()
            .map_or(0, |m| m.get(name).copied().unwrap_or(0));
        // SAFETY: `interface` stored the host's table of this interface before it handed out
        // the filtered one whose function calls this.
        unsafe { (real as *const T).as_ref() }.unwrap_or_else(|| std::process::abort())
    }

    /// The copy of `table` handed out for `name`, made once: at most `size` bytes of it, the
    /// functions in `replace` (offset, function) replaced where the copy has them.
    fn handed(
        &self,
        name: &str,
        table: *const c_void,
        cap: Option<(u16, u32)>,
        replace: &[(usize, usize)],
    ) -> *const c_void {
        let Ok(mut handed) = self.handed.lock() else {
            return table;
        };
        if let Some(&copy) = handed.get(name) {
            return copy as *const c_void;
        }
        // SAFETY: every table starts with its size (u32).
        let size = unsafe { table.cast::<u32>().read() };
        let size = cap.map_or(size, |(_, c)| c.min(size));
        let len = size as usize;
        let mut copy = vec![0u64; len.div_ceil(8).max(1)].into_boxed_slice();
        // SAFETY: `len` bytes of the table are readable and the copy holds at least as many.
        unsafe {
            std::ptr::copy_nonoverlapping(table.cast::<u8>(), copy.as_mut_ptr().cast::<u8>(), len);
        }
        let words = copy.as_mut_ptr();
        // SAFETY: the size field (and an interface table's minor at offset 6) lie in the copy.
        unsafe {
            words.cast::<u32>().write(size);
            if let Some((minor, _)) = cap {
                words.cast::<u16>().add(3).write(minor);
            }
        }
        for &(offset, function) in replace {
            if offset + 8 <= len && offset % 8 == 0 {
                // Tables are 8-byte aligned arrays of function pointers after the header.
                copy[offset / 8] = function as u64;
            }
        }
        let copy = Box::leak(copy).as_ptr().cast::<c_void>();
        handed.insert(name.to_owned(), copy as usize);
        copy
    }
}

/// `str` of a borrowed `Str`; empty when it is not UTF-8.
fn text(s: &abi::Str) -> &str {
    if s.len == 0 {
        return "";
    }
    // SAFETY: a `Str` argument points at `len` readable bytes for the call.
    let bytes = unsafe { std::slice::from_raw_parts(s.ptr, s.len) };
    std::str::from_utf8(bytes).unwrap_or("")
}

/// Refuses a call with `code` and the message `last_error` returns.
fn refuse(code: Status, message: String) -> Status {
    ERROR.with(|e| *e.borrow_mut() = Some(message));
    code
}

/// The name of a key, through the real host.
fn key_name(plugin: abi::PluginId, key: abi::Key) -> Option<String> {
    let real = state().real::<data::Data>(data::Data::NAME);
    // SAFETY: the real host's function with a valid buffer.
    crate::read_string(|out| unsafe { (real.key_name)(plugin, key, out) })
}

unsafe extern "C" fn interface(
    plugin: abi::PluginId,
    name: abi::Str,
    major: u16,
    min_minor: u16,
    minor_out: *mut u16,
) -> *const c_void {
    let st = state();
    let interface = text(&name).to_owned();
    let cap = st.profile.tables.get(&interface).copied();
    if cap.is_some_and(|(minor, _)| min_minor > minor) {
        return std::ptr::null();
    }
    let mut found = 0u16;
    // SAFETY: the real host's function with the caller's arguments and a valid out pointer.
    let table = unsafe { (st.root.interface)(plugin, name, major, min_minor, &raw mut found) };
    if table.is_null() {
        return table;
    }
    let found = cap.map_or(found, |(minor, _)| found.min(minor));
    // SAFETY: the caller passes null or a valid out pointer.
    if let Some(out) = unsafe { minor_out.as_mut() } {
        *out = found;
    }
    if major != 1 {
        return table;
    }
    let replace: &[(usize, usize)] = match interface.as_str() {
        data::Data::NAME => &[
            (offset_of!(data::Data, game), game as *const () as usize),
            (
                offset_of!(data::Data, registry_entries),
                registry_entries as *const () as usize,
            ),
            (
                offset_of!(data::Data, registry_entry),
                registry_entry as *const () as usize,
            ),
            (
                offset_of!(data::Data, tag_entries),
                tag_entries as *const () as usize,
            ),
            (
                offset_of!(data::Data, block_type),
                block_type as *const () as usize,
            ),
            (
                offset_of!(data::Data, item_type),
                item_type as *const () as usize,
            ),
        ],
        blocks::Blocks::NAME => &[(
            offset_of!(blocks::Blocks, parse_state),
            parse_state as *const () as usize,
        )],
        items::Items::NAME => &[
            (
                offset_of!(items::Items, create),
                create as *const () as usize,
            ),
            (
                offset_of!(items::Items, component),
                component as *const () as usize,
            ),
            (
                offset_of!(items::Items, set_component),
                set_component as *const () as usize,
            ),
        ],
        _ if cap.is_none() => return table,
        _ => &[],
    };
    for known in [data::Data::NAME, blocks::Blocks::NAME, items::Items::NAME] {
        if known == interface
            && let Ok(mut real) = st.real.lock()
        {
            real.insert(known, table as usize);
        }
    }
    st.handed(&interface, table, cap, replace)
}

unsafe extern "C" fn last_error(out: *mut abi::StrBuf) -> Status {
    let mine = ERROR.with(|e| e.borrow_mut().take());
    let Some(message) = mine else {
        // SAFETY: the real host's function with the caller's buffer.
        return unsafe { (state().root.last_error)(out) };
    };
    // SAFETY: the caller passes a valid buffer.
    let Some(buf) = (unsafe { out.as_mut() }) else {
        return status::INVALID_ARGUMENT;
    };
    buf.len = message.len();
    if buf.cap < message.len() {
        ERROR.with(|e| *e.borrow_mut() = Some(message));
        return status::BUFFER_TOO_SMALL;
    }
    // SAFETY: the buffer holds `cap` bytes, at least the message's.
    unsafe { std::ptr::copy_nonoverlapping(message.as_ptr(), buf.ptr, message.len()) };
    status::OK
}

/// A list sink that passes on what `keep` accepts.
struct Filter<'a, T> {
    out: &'a abi::ListSink<T>,
    keep: &'a dyn Fn(&T) -> bool,
}

unsafe extern "C" fn filtered_push<T>(state: *mut c_void, item: *const T) {
    // SAFETY: `state` is the `Filter` of the running call, `item` valid for the push.
    let (filter, item) = unsafe { (&*state.cast::<Filter<'_, T>>(), &*item) };
    if (filter.keep)(item) {
        // SAFETY: the caller's sink, with an element valid for the push.
        unsafe { (filter.out.push)(filter.out.state, item) };
    }
}

/// Runs `call` with a sink that passes on to `out` what `keep` accepts.
fn filter_list<T>(
    out: *const abi::ListSink<T>,
    keep: &dyn Fn(&T) -> bool,
    call: impl FnOnce(*const abi::ListSink<T>) -> Status,
) -> Status {
    // SAFETY: the caller passes a valid sink.
    let Some(out) = (unsafe { out.as_ref() }) else {
        return call(out);
    };
    let mut filter = Filter { out, keep };
    let sink = abi::ListSink {
        size: out.size,
        state: (&raw mut filter).cast::<c_void>(),
        push: filtered_push::<T>,
    };
    call(&raw const sink)
}

unsafe extern "C" fn game(
    plugin: abi::PluginId,
    out: abi::OutParam<abi::Each<data::GameInfo>>,
) -> Status {
    let st = state();
    let real = st.real::<data::Data>(data::Data::NAME);
    let p = &st.profile;
    // The record as the layer reads it, with the profile's version; kept for the push.
    let edited: RefCell<Option<data::GameInfo>> = RefCell::new(None);
    let status = filter_list(
        out,
        &|item: &data::GameInfo| {
            let mut info = *item;
            info.minecraft = crate::str(&p.minecraft);
            info.data_version = p.data_version;
            info.protocol = p.protocol;
            *edited.borrow_mut() = Some(info);
            false
        },
        // SAFETY: the real host's function with a valid sink.
        |sink| unsafe { (real.game)(plugin, sink) },
    );
    if status != status::OK {
        return status;
    }
    // SAFETY: the caller passes a valid sink.
    if let (Some(info), Some(out)) = (edited.into_inner(), unsafe { out.as_ref() }) {
        // SAFETY: the caller's sink with a record valid for the push.
        unsafe { (out.push)(out.state, &raw const info) };
    }
    status
}

unsafe extern "C" fn registry_entries(
    plugin: abi::PluginId,
    registry: abi::Str,
    out: abi::OutParam<abi::Each<abi::Str>>,
) -> Status {
    let st = state();
    let real = st.real::<data::Data>(data::Data::NAME);
    let name = normalize(text(&registry));
    filter_list(
        out,
        &|entry: &abi::Str| st.profile.knows(&name, text(entry)),
        // SAFETY: the real host's function with the caller's arguments and a valid sink.
        |sink| unsafe { (real.registry_entries)(plugin, registry, sink) },
    )
}

unsafe extern "C" fn tag_entries(
    plugin: abi::PluginId,
    registry: abi::Str,
    tag: abi::Str,
    out: abi::OutParam<abi::Each<abi::Str>>,
) -> Status {
    let st = state();
    let real = st.real::<data::Data>(data::Data::NAME);
    let name = normalize(text(&registry));
    filter_list(
        out,
        &|entry: &abi::Str| st.profile.knows(&name, text(entry)),
        // SAFETY: the real host's function with the caller's arguments and a valid sink.
        |sink| unsafe { (real.tag_entries)(plugin, registry, tag, sink) },
    )
}

unsafe extern "C" fn registry_entry(
    plugin: abi::PluginId,
    registry: abi::Str,
    entry: abi::Str,
    out: abi::OutParam<abi::Str>,
) -> Status {
    let st = state();
    let name = normalize(text(&registry));
    if !st.profile.knows(&name, text(&entry)) {
        return refuse(
            status::NOT_FOUND,
            format!(
                "no {} in registry {name} (simulated older host)",
                text(&entry)
            ),
        );
    }
    let real = st.real::<data::Data>(data::Data::NAME);
    // SAFETY: the real host's function with the caller's arguments.
    unsafe { (real.registry_entry)(plugin, registry, entry, out) }
}

/// Refuses a key the profile's `registry` does not list.
fn known_key(plugin: abi::PluginId, registry: &str, key: abi::Key) -> Result<(), Status> {
    match key_name(plugin, key) {
        Some(name) if !state().profile.knows(registry, &name) => Err(refuse(
            status::NOT_FOUND,
            format!("no {name} in registry {registry} (simulated older host)"),
        )),
        _ => Ok(()),
    }
}

unsafe extern "C" fn block_type(
    plugin: abi::PluginId,
    block: abi::Key,
    out: abi::OutParam<data::BlockTypeInfo>,
) -> Status {
    if let Err(code) = known_key(plugin, BLOCK, block) {
        return code;
    }
    let real = state().real::<data::Data>(data::Data::NAME);
    // SAFETY: the real host's function with the caller's arguments.
    unsafe { (real.block_type)(plugin, block, out) }
}

unsafe extern "C" fn item_type(
    plugin: abi::PluginId,
    item: abi::Key,
    out: abi::OutParam<data::ItemTypeInfo>,
) -> Status {
    if let Err(code) = known_key(plugin, ITEM, item) {
        return code;
    }
    let real = state().real::<data::Data>(data::Data::NAME);
    // SAFETY: the real host's function with the caller's arguments.
    unsafe { (real.item_type)(plugin, item, out) }
}

unsafe extern "C" fn parse_state(
    plugin: abi::PluginId,
    state_text: abi::Str,
    out: abi::OutParam<abi::BlockState>,
) -> Status {
    let t = text(&state_text);
    let block = t.split(['[', '{']).next().unwrap_or("").trim();
    if !state().profile.knows(BLOCK, block) {
        return refuse(
            status::INVALID_ARGUMENT,
            format!("unknown block {block} (simulated older host)"),
        );
    }
    let real = state().real::<blocks::Blocks>(blocks::Blocks::NAME);
    // SAFETY: the real host's function with the caller's arguments.
    unsafe { (real.parse_state)(plugin, state_text, out) }
}

unsafe extern "C" fn create(
    plugin: abi::PluginId,
    kind: abi::Key,
    count: u32,
    out: abi::OutParam<abi::ItemStack>,
) -> Status {
    if let Err(code) = known_key(plugin, ITEM, kind) {
        return code;
    }
    let real = state().real::<items::Items>(items::Items::NAME);
    // SAFETY: the real host's function with the caller's arguments.
    unsafe { (real.create)(plugin, kind, count, out) }
}

/// Refuses a data component the profile does not list.
fn known_component(name: &abi::Str) -> Result<(), Status> {
    let component = text(name);
    if state().profile.knows(COMPONENT, component) {
        Ok(())
    } else {
        Err(refuse(
            status::NOT_FOUND,
            format!("unknown data component {component} (simulated older host)"),
        ))
    }
}

unsafe extern "C" fn component(
    plugin: abi::PluginId,
    stack: abi::ItemStack,
    name: abi::Str,
    out: abi::OutParam<abi::Str>,
) -> Status {
    if let Err(code) = known_component(&name) {
        return code;
    }
    let real = state().real::<items::Items>(items::Items::NAME);
    // SAFETY: the real host's function with the caller's arguments.
    unsafe { (real.component)(plugin, stack, name, out) }
}

unsafe extern "C" fn set_component(
    plugin: abi::PluginId,
    stack: abi::ItemStack,
    name: abi::Str,
    snbt: abi::Str,
) -> Status {
    if let Err(code) = known_component(&name) {
        return code;
    }
    let real = state().real::<items::Items>(items::Items::NAME);
    // SAFETY: the real host's function with the caller's arguments.
    unsafe { (real.set_component)(plugin, stack, name, snbt) }
}

#[cfg(test)]
mod tests;
