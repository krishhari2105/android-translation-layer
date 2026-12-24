// Runs an APK with ART, the ATL Java framework and the Skia backend
// (libtranslation_layer_main.so). The backend draws on the Wayland window of the host with GLES and gets
// the remote keys as Android key events.
use super::devices::{Device, Devices, Sink};
use super::{Ptr, art, cstring, frames, items, join, loader};
use crate::odex::Odex;
use serde_json::Value;
use std::ffi::{c_char, c_int};
use std::os::fd::AsRawFd;
use std::path::Path;
use std::ptr;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicPtr, AtomicUsize, Ordering};
use std::time::{Duration, Instant};
use tizenforge_app::{Application, Event};
use tizenforge_gamepad::GamepadsEvent;
use tizenforge_media::MediaEvent;
use tizenforge_packages::PackagesEvent;
use tizenforge_speech::SpeechEvent;
use tizenforge_system::{SystemEvent, SystemSettingsKey};
use tizenforge_window::{self as window, Window, egl};
use wayland_client::backend::ReadEventsGuard;

const ACTION_DOWN: c_int = 0;
const ACTION_UP: c_int = 1;
const AKEYCODE_BACK: i32 = 4;
const AKEYCODE_DPAD_UP: i32 = 19;
const AKEYCODE_DPAD_DOWN: i32 = 20;
const AKEYCODE_DPAD_LEFT: i32 = 21;
const AKEYCODE_DPAD_RIGHT: i32 = 22;
const AKEYCODE_DPAD_CENTER: i32 = 23;
const KEY_REPEAT_DELAY: Duration = Duration::from_millis(400);
const KEY_REPEAT_INTERVAL: Duration = Duration::from_millis(50);

// Grab media keys so Tizen does not show its "Not Available" toast when the remote sends them.
const MEDIA_KEYS: &[u32] = &[
    window::key::STOP,
    window::key::REWIND,
    window::key::PLAY,
    window::key::PAUSE,
    window::key::FAST_FORWARD,
    244, // XF86PlayBack (play/pause)
    518, // media next
    519, // media previous
    520, // media play/pause
];

#[derive(Clone, Copy, PartialEq)]
enum Held {
    // A replayed key by its Android key code, for the key callback.
    Code(i32),
    // A key of a seat device by its Linux key code.
    Scan(c_int, u32),
}

// A Wayland compositor sends no key repeats; the client makes them from the held key.
thread_local! {
    static HELD_KEY: std::cell::Cell<Option<(Held, Instant)>> = const { std::cell::Cell::new(None) };
    static DEVICES: std::cell::RefCell<Option<Devices>> = const { std::cell::RefCell::new(None) };
}

#[repr(C)]
struct Input {
    user: Ptr,
    key: Option<unsafe extern "C" fn(Ptr, c_int, c_int)>,
    touch: Option<unsafe extern "C" fn(Ptr, c_int, c_int, c_int)>,
    device_added: Option<unsafe extern "C" fn(Ptr, *const super::devices::DeviceDesc)>,
    device_removed: Option<unsafe extern "C" fn(Ptr, c_int)>,
    device_event: Option<unsafe extern "C" fn(Ptr, c_int, i64, c_int, c_int, c_int)>,
}

#[repr(C)]
struct Host {
    ctx: Ptr,
    width: c_int,
    height: c_int,
    fd: c_int,
    prepare: unsafe extern "C" fn(Ptr),
    dispatch: unsafe extern "C" fn(Ptr, c_int),
    swap: unsafe extern "C" fn(Ptr),
    should_quit: unsafe extern "C" fn(Ptr) -> c_int,
    apk: *const c_char,
    data_dir: *const c_char,
    font_dir: *const c_char,
    input: Input,
    video_surface: u32,
    app_swap: unsafe extern "C" fn(Ptr, Ptr, Ptr),
    input_devices: Option<unsafe extern "C" fn(Ptr)>,
    visibility: Option<unsafe extern "C" fn(c_int)>,
}

type Main = unsafe extern "C" fn(art::Env, *mut Host) -> c_int;

enum Replay {
    Key(i32, bool),
    Touch(c_int, c_int, c_int),
}

struct Context {
    app: *const Application,
    window: *const Window,
    egl: egl::Context,
    start: Instant,
    seconds: u64,
    replay: Vec<(u64, Replay)>,
    next: usize,
    quit_file: String,
    quit_checked: Instant,
    // keys_from=playback: the replay times count from the media start, which the backend marks with this file
    started_file: Option<String>,
    replay_start: Option<Instant>,
    rss_logged: Instant,
    // the events before the window
    early: Vec<Event>,
    // held during the sleep of the loop
    read: Option<ReadEventsGuard>,
}

static HOST: AtomicPtr<Host> = AtomicPtr::new(ptr::null_mut());
static QUIT: AtomicBool = AtomicBool::new(false);
static WAKE: AtomicI32 = AtomicI32::new(-1);
static WEBVIEW_USED: AtomicUsize = AtomicUsize::new(0);
#[cfg(target_arch = "arm")]
const LAUNCH_LIMIT: Duration = Duration::from_secs(2);
const STOP_GRACE: Duration = Duration::from_millis(500);

unsafe extern "C" {
    fn on_exit(function: unsafe extern "C" fn(c_int, Ptr), arg: Ptr) -> c_int;
}

fn text(error: impl std::fmt::Display) -> String {
    error.to_string()
}

// The backend often does not return after onDestroy, so the process ends itself soon after the stop.
pub fn stop() {
    log!("atl: quit by terminate");
    QUIT.store(true, Ordering::SeqCst);
    let fd = WAKE.load(Ordering::SeqCst);
    if fd >= 0 {
        let one = 1u64;
        unsafe { libc::write(fd, (&one as *const u64).cast(), 8) };
    }
    std::thread::spawn(|| {
        std::thread::sleep(STOP_GRACE);
        log!("atl: no return {} ms after terminate, exit", STOP_GRACE.as_millis());
        unsafe {
            art::at_exit(0, ptr::null_mut());
            libc::_exit(0);
        }
    });
}

// ART finds the odex files next to the APK. Odex files of another ATL package are stale, so ART gets a link to the APK
// in the folder of the files that the TV compiled, or in a folder without odex files.
fn without_stale_odex(
    apk: String,
    splits: &[String],
    atl_dir: &str,
    app_data: &str,
    resource_profile: &str,
    session: &Value,
) -> (String, Option<Odex>) {
    let Some(wanted) = session["odex_stamp"].as_str() else { return (apk, None) };
    let found = std::fs::read_to_string(join(atl_dir, "odex-stamp")).unwrap_or_default();
    let found = found.trim();
    if found == wanted {
        return (apk, None);
    }
    log!(
        "atl: the odex files are for ATL package {wanted}, not {}, so ART runs the APK without them",
        if found.is_empty() { "an unknown one" } else { found }
    );
    // A test run with a profile, with more classes or without a compile must not change the files of the user.
    let test = ["profile", "framework_profile", "class_path"].iter().any(|key| !session[key].is_null());
    if test || session["compile"].as_bool() == Some(false) {
        return (without_odex(apk, app_data), None);
    }
    let odex = match Odex::open(Path::new(&join(app_data, "odex")), Path::new(&apk), splits, found, Path::new(resource_profile)) {
        Ok(odex) => odex,
        Err(e) => {
            log!("atl: no compile of {apk}: {e}");
            return (without_odex(apk, app_data), None);
        }
    };
    match odex.apk.as_ref().and_then(|link| link.to_str()).map(String::from) {
        Some(link) => {
            log!("atl: ART uses the odex files that the TV compiled, {link}");
            (link, Some(odex))
        }
        None => (without_odex(apk, app_data), Some(odex)),
    }
}

/// The splits of an app are next to its APK, and their names start with `split_`.
fn splits(apk: &Path) -> Vec<String> {
    let files = apk.parent().and_then(|folder| std::fs::read_dir(folder).ok()).into_iter().flatten().flatten();
    let mut splits: Vec<_> = files
        .filter(|file| file.file_name().to_str().is_some_and(|name| name.starts_with("split_") && name.ends_with(".apk")))
        .map(|file| file.path().to_string_lossy().into_owned())
        .collect();
    splits.sort();
    splits
}

fn without_odex(file: String, app_data: &str) -> String {
    link_into(&join(app_data, "no-odex"), file)
}

fn link_into(folder: &str, file: String) -> String {
    let link = join(folder, file.rsplit('/').next().unwrap_or("app.apk"));
    let _ = std::fs::create_dir(folder);
    let _ = std::fs::remove_file(&link);
    match std::os::unix::fs::symlink(&file, &link) {
        Ok(()) => link,
        Err(e) => {
            log!("atl: no link to {file}: {e}");
            file
        }
    }
}

fn webview_used() -> bool {
    let used = WEBVIEW_USED.load(Ordering::SeqCst);
    used != 0 && unsafe { std::mem::transmute::<usize, unsafe extern "C" fn() -> c_int>(used)() != 0 }
}

pub fn run(app: &Application, data_dir: &str, resource_dir: &str, session: &Value, width: i32, height: i32) -> Result<(), String> {
    let atl_dir = join(data_dir, session["atl_dir"].as_str().unwrap_or("atl"));
    let lib_dir = join(&atl_dir, "lib");
    let app_data = join(data_dir, session["app_data"].as_str().unwrap_or("app-data"));
    let _ = std::fs::create_dir(&app_data);
    let apk_name = session["apk"].as_str().unwrap_or("app.apk");
    let splits = splits(Path::new(&join(data_dir, apk_name)));
    let build_profile = join(resource_dir, "build.prof");
    let (apk, odex) = without_stale_odex(join(data_dir, apk_name), &splits, &atl_dir, &app_data, &build_profile, session);
    let default_lib = format!("app-lib/{}", apk_name.trim_end_matches(".apk"));
    let app_lib = join(data_dir, session["app_lib"].as_str().unwrap_or(&default_lib));
    let framework = match session["framework"].as_str() {
        Some(path) => join(data_dir, path),
        None => join(&atl_dir, "framework.jar"),
    };
    // ART does not profile code with a speed odex file, so a profile of the framework runs it without its odex file.
    let framework_profile = session["framework_profile"].as_str();
    let framework = if framework_profile.is_some() { without_odex(framework, &app_data) } else { framework };
    let framework_jar = framework.clone();
    let class_path = std::iter::once(framework)
        .chain(items(&session["class_path"]).iter().filter_map(Value::as_str).map(|file| join(data_dir, file)))
        .collect::<Vec<_>>()
        .join(":");
    // The bionic linker of libdl_bio reads both when ART loads it.
    art::set_env("XDG_DATA_DIRS", &join(&atl_dir, "share"));
    art::set_env("ANDROID_TZDATA_ROOT", &join(&atl_dir, "share/atltv/tzdata"));
    // The bionic linker loads only the libraries in these folders, and it gives all others to glibc.
    let bionic_path = std::iter::once(app_lib.clone())
        .chain(items(&session["bionic_dirs"]).iter().filter_map(Value::as_str).map(|d| join(data_dir, d)))
        .collect::<Vec<_>>()
        .join(":");
    art::set_env("BIONIC_LD_LIBRARY_PATH", &bionic_path);
    let (create, mut options) = art::load(data_dir, session, &class_path)?;
    if odex.is_some() {
        options.extend(art::PROFILE_OPTIONS.map(cstring));
    }
    let app_class_path = std::iter::once(apk.clone())
        .chain(splits.into_iter().map(|split| match &odex {
            Some(odex) => odex.split(split),
            None => split,
        }))
        .collect::<Vec<_>>()
        .join(":");
    options.push(cstring(&format!("-Datl.app.class.path={app_class_path}")));
    options.push(cstring(&format!("-Datl.framework.resources={}", join(&atl_dir, "framework-res.apk"))));
    let art_lib = join(&join(data_dir, session["art_root"].as_str().unwrap_or("art")), "lib/art");
    options.push(cstring(&format!("-Djava.library.path={lib_dir}:{app_lib}:{art_lib}")));
    options.push(cstring(&format!("-Datl.app.library.path={lib_dir}:{app_lib}:{art_lib}")));
    options.push(cstring(&format!("-Datl.app.library.dir={app_lib}")));
    options.push(cstring(&format!("-Datl.font.dir={}", join(&atl_dir, "fonts"))));
    if let Some(zone) = time_zone() {
        options.push(cstring(&format!("-Duser.timezone={zone}")));
    }
    let (early, intent) = first_events(app);
    if let Some(intent) = intent {
        options.push(cstring(&format!("-Datltv.intent={intent}")));
    }
    if Path::new(&join(data_dir, "mute")).exists() {
        options.push(cstring("-Datltv.mute=true"));
    }
    loader::add_search_dir(&lib_dir);
    frames::configure(data_dir, &items(&session["dump"]).iter().filter_map(Value::as_f64).map(|n| n as u32).collect::<Vec<_>>());

    let replay = replay_list(session);
    let seconds = session["seconds"].as_f64().unwrap_or(0.0) as u64;
    let paths = [cstring(&apk), cstring(&app_data), cstring(&join(&atl_dir, "fonts"))];
    let mut result = Ok(());
    art::on_large_stack(|| {
        result = (|| unsafe {
            let window = Window::new(app).map_err(text)?;
            if let Err(e) = window.grab_keys(MEDIA_KEYS, window::Grab::Topmost) {
                log!("atl: media key grab failed: {e}");
            }
            let video_surface = window.resource_id().unwrap_or_else(|e| {
                log!("atl: no video surface: {e}");
                0
            });
            let egl = egl::Context::with_config(&window, egl::Config::ES2_ARGB).map_err(text)?;
            match window::gl::load(&egl) {
                Ok(gl) => {
                    use window::glow::HasContext;
                    let text = gl.get_parameter_string(window::glow::VERSION);
                    log!("egl: GL_VERSION {text}");
                    crate::system::set_gles_version(crate::system::gles_version_of(&text).unwrap_or(0));
                }
                Err(e) => log!("egl: no GL functions: {e}"),
            }
            let backend = loader::global_library("libtranslation_layer_main.so")?;
            let main: Main = std::mem::transmute(loader::symbol(backend, "atltv_main").ok_or("the backend has no atltv_main")?);
            super::keyboard::attach(&window, backend);
            super::screen::attach(backend);
            WEBVIEW_USED.store(loader::symbol(backend, "atltv_webview_used").unwrap_or(0), Ordering::SeqCst);
            let (vm, env) = art::create_vm(create, &options)?;
            if let Some(zone) = time_zone() {
                art::set_default_time_zone(env, &zone);
            }
            if let Some(profile) = session["profile"].as_str() {
                art::register_profile(env, &join(&app_data, profile), &app_class_path);
            }
            if let Some(odex) = odex {
                art::register_profile(env, &odex.profile.to_string_lossy(), &app_class_path);
                let command = art::dex2oat(data_dir, session);
                std::thread::spawn(move || {
                    if let Err(e) = command.and_then(|command| odex.watch(&command)) {
                        log!("atl: no compile of the APK: {e}");
                    }
                });
            }
            if let Some(profile) = framework_profile {
                art::register_profile(env, &join(&app_data, profile), &framework_jar);
            }
            // ART looks for the boot image in ANDROID_ROOT, but the CA store of the backend is there too.
            art::set_env("XDG_DATA_HOME", &atl_dir);
            if Path::new(&join(&atl_dir, "etc/security/cacerts")).exists() {
                art::set_env("ANDROID_ROOT", &atl_dir);
            }
            on_exit(art::at_exit, ptr::null_mut());
            let quit_file = join(data_dir, "quit");
            let _ = std::fs::remove_file(&quit_file);
            let started_file = (session["keys_from"].as_str() == Some("playback")).then(|| join(&app_data, "media-started"));
            if let Some(file) = &started_file {
                let _ = std::fs::remove_file(file);
            }
            let start = Instant::now();
            let replay_start = started_file.is_none().then_some(start);
            let mut context = Context {
                app,
                window: &window,
                egl,
                start,
                seconds,
                replay,
                next: 0,
                quit_file,
                quit_checked: Instant::now(),
                started_file,
                replay_start,
                rss_logged: Instant::now(),
                early,
                read: None,
            };
            let devices = Devices::new(app, app.fd().as_raw_fd());
            let wake = libc::eventfd(0, libc::EFD_NONBLOCK | libc::EFD_CLOEXEC);
            if wake >= 0 {
                devices.watch(wake);
                WAKE.store(wake, Ordering::SeqCst);
            }
            let fd = devices.fd();
            DEVICES.with(|d| *d.borrow_mut() = Some(devices));
            let mut host = Host {
                ctx: (&mut context as *mut Context).cast(),
                width,
                height,
                fd,
                prepare: host_prepare,
                dispatch: host_dispatch,
                swap: host_swap,
                should_quit: host_should_quit,
                apk: paths[0].as_ptr(),
                data_dir: paths[1].as_ptr(),
                font_dir: paths[2].as_ptr(),
                input: Input {
                    user: ptr::null_mut(),
                    key: None,
                    touch: None,
                    device_added: None,
                    device_removed: None,
                    device_event: None,
                },
                video_surface,
                app_swap: host_app_swap,
                input_devices: Some(host_input_devices),
                visibility: None,
            };
            HOST.store(&mut host, Ordering::Release);
            crate::speech::set_application(Some(app));
            let memory_watch = crate::memory::watch(app);
            let status = main(env, &mut host);
            drop(memory_watch);
            crate::speech::set_application(None);
            HOST.store(ptr::null_mut(), Ordering::Release);
            DEVICES.with(|d| d.borrow_mut().take());
            log!("atl: atltv_main returned {status} after {} ms, {} frames", context.start.elapsed().as_millis(), frames::count());
            let code = if status == 0 { 0 } else { 1 };
            crate::player::wait_closed(art::PLAYER_CLOSE_LIMIT);
            // The backend skips ewk_shutdown, which crashes the engine, and an exit handler of the engine runs without end.
            if webview_used() {
                log!("atl: the WebView engine is loaded, so the process ends now");
                art::at_exit(code, ptr::null_mut());
                libc::_exit(code);
            }
            drop(context);
            super::keyboard::detach();
            drop(window);
            if !art::destroy(vm, code, Duration::from_secs(5)) {
                art::at_exit(code, ptr::null_mut());
                libc::_exit(code);
            }
            if status == 0 { Ok(()) } else { Err(format!("atl: the app exit status is {status}")) }
        })();
    })?;
    result
}

// /etc/localtime is a chain of links that ends in /usr/share/zoneinfo/<zone>.
fn time_zone() -> Option<String> {
    let mut path = std::path::PathBuf::from("/etc/localtime");
    for _ in 0..4 {
        path = std::fs::read_link(&path).ok()?;
        if let Some((_, zone)) = path.to_str()?.split_once("zoneinfo/") {
            return Some(zone.to_string());
        }
    }
    None
}

fn replay_list(session: &Value) -> Vec<(u64, Replay)> {
    let number = |item: &Value, i: usize| items(item).get(i).and_then(Value::as_f64).unwrap_or(0.0);
    let mut list: Vec<(u64, Replay)> = Vec::new();
    for key in items(&session["keys"]) {
        let down = items(key).get(2).and_then(Value::as_bool).unwrap_or(false);
        list.push((number(key, 0) as u64, Replay::Key(number(key, 1) as i32, down)));
    }
    for touch in items(&session["touches"]) {
        let at = number(touch, 0) as u64;
        let (x, y) = (number(touch, 2) as c_int, number(touch, 3) as c_int);
        match items(touch).get(1).and_then(Value::as_str) {
            Some("down") => list.push((at, Replay::Touch(ACTION_DOWN, x, y))),
            Some("up") => list.push((at, Replay::Touch(ACTION_UP, x, y))),
            _ => {
                list.push((at, Replay::Touch(ACTION_DOWN, x, y)));
                list.push((at + 80, Replay::Touch(ACTION_UP, x, y)));
            }
        }
    }
    list.sort_by_key(|(at, _)| *at);
    list
}

// Keyboard keys and the TV remote keys from /usr/share/X11/xkb/tizen_key_layout.txt.
fn android_key(key: u32) -> Option<i32> {
    const LETTERS: &[(u32, u8)] = &[
        (16, b'q'),
        (17, b'w'),
        (18, b'e'),
        (19, b'r'),
        (20, b't'),
        (21, b'y'),
        (22, b'u'),
        (23, b'i'),
        (24, b'o'),
        (25, b'p'),
        (30, b'a'),
        (31, b's'),
        (32, b'd'),
        (33, b'f'),
        (34, b'g'),
        (35, b'h'),
        (36, b'j'),
        (37, b'k'),
        (38, b'l'),
        (44, b'z'),
        (45, b'x'),
        (46, b'c'),
        (47, b'v'),
        (48, b'b'),
        (49, b'n'),
        (50, b'm'),
    ];
    if let Some(&(_, letter)) = LETTERS.iter().find(|(code, _)| *code == key) {
        return Some(29 + (letter - b'a') as i32);
    }
    Some(match key {
        2..=10 => 8 + key as i32 - 2,
        11 => 7,
        12 => 69,
        13 => 70,
        14 => 67,
        15 => 61,
        26 => 71,
        27 => 72,
        39 => 74,
        40 => 75,
        41 => 68,
        42 => 59,
        43 => 73,
        51 => 55,
        52 => 56,
        53 => 76,
        54 => 60,
        57 => 62,
        96 => 66,
        59 => 183,
        60 => 184,
        61 => 185,
        62 => 186,
        87 => 167,
        88 => 166,
        130 => 172,
        140 => 82,
        166 => 86,
        167 => 130,
        168 => 89,
        182 => 229,
        188 => 165,
        200 => 126,
        201 => 127,
        207 => 175,
        208 => 87,
        217 => 84,
        244 => 85,
        393 => 86,
        396 => 82,
        400 => 92,
        401 => 93,
        518 => 88,
        519 => 90,
        520 => 85,
        _ => return None,
    })
}

// Called from the Wayland key listener, which runs inside host_dispatch on the backend thread.
// The keys are Linux key codes from the Wayland keyboard of the TV remote. They go to a seat device, whose key
// layout Tizen_Remote.kl maps them as android_key does. Without a seat device they go to the key callback.
pub fn on_wayland_key(key: u32, pressed: bool) {
    // stderr goes through the log process, so a slow disk does not delay the key. The log must not show typed text.
    if pressed && types_text_key(key) {
        crate::backend::write_log("input: a text key");
    } else if pressed {
        crate::backend::write_log(&format!("input: key {key} {}", key_name(key)));
    }
    // Tizen handles XF86Home but also forwards its press and release to the
    // old window. Sending KEYCODE_UNKNOWN to a player opens its controls.
    if key == 63 {
        return;
    }
    if key == 174 {
        log!("input: quit by the exit key");
        QUIT.store(true, Ordering::Relaxed);
        return;
    }
    if matches!(key, 1 | 158) && super::keyboard::takes_back(pressed) {
        return;
    }
    if key == 103 && super::keyboard::takes_up(pressed) {
        return;
    }
    let device = DEVICES.with(|d| d.borrow().as_ref().and_then(|d| d.seat_device_for(key)));
    if let Some(id) = device {
        if matches!(key, 103 | 105 | 106 | 108) {
            hold(Held::Scan(id, key), pressed);
        }
        seat_key(id, key, pressed as i32);
        return;
    }
    let code = match key {
        103 => AKEYCODE_DPAD_UP,
        108 => AKEYCODE_DPAD_DOWN,
        105 => AKEYCODE_DPAD_LEFT,
        106 => AKEYCODE_DPAD_RIGHT,
        28 | 0x160 | 0x161 => AKEYCODE_DPAD_CENTER,
        1 | 158 => AKEYCODE_BACK,
        other => match android_key(other) {
            Some(code) => code,
            None => {
                log!("input: key {other} has no Android key");
                return;
            }
        },
    };
    press_key(code, pressed);
}

/// The digits, the letters and the signs of linux/input-event-codes.h. The remote can also type a PIN with the digits.
fn types_text_key(key: u32) -> bool {
    matches!(key, 2..=13 | 16..=27 | 30..=41 | 43..=53 | 55 | 57 | 71..=83 | 86 | 89 | 98 | 117 | 121 | 124 | 0x200..=0x20b)
}

fn key_name(key: u32) -> &'static str {
    match key {
        1 | 158 => "Back",
        28 | 0x160 | 0x161 => "OK",
        63 => "Home",
        103 => "Up",
        105 => "Left",
        106 => "Right",
        108 => "Down",
        174 => "Exit",
        _ => "",
    }
}

fn hold(key: Held, pressed: bool) {
    HELD_KEY.with(|held| {
        if pressed {
            held.set(Some((key, Instant::now() + KEY_REPEAT_DELAY)));
        } else if held.get().is_some_and(|(k, _)| k == key) {
            held.set(None);
        }
    });
}

fn press_key(code: i32, pressed: bool) {
    if (AKEYCODE_DPAD_UP..=AKEYCODE_DPAD_RIGHT).contains(&code) {
        hold(Held::Code(code), pressed);
    }
    send_key(code, pressed);
}

fn replay_key(code: i32, pressed: bool) {
    let remote_key = match code {
        AKEYCODE_DPAD_UP => 103,
        AKEYCODE_DPAD_DOWN => 108,
        AKEYCODE_DPAD_LEFT => 105,
        AKEYCODE_DPAD_RIGHT => 106,
        AKEYCODE_DPAD_CENTER => 28,
        AKEYCODE_BACK => 1,
        _ => return press_key(code, pressed),
    };
    on_wayland_key(remote_key, pressed);
}

fn types_text(code: i32) -> bool {
    matches!(code, 7..=18 | 29..=56 | 59..=62 | 68..=77 | 81)
}

struct HostSink;

impl Sink for HostSink {
    fn added(&mut self, device: &Device) {
        let host = HOST.load(Ordering::Acquire);
        unsafe {
            if let Some(added) = host.as_ref().and_then(|h| h.input.device_added) {
                added((*host).input.user, device.desc());
            }
        }
    }

    fn removed(&mut self, id: c_int) {
        let host = HOST.load(Ordering::Acquire);
        unsafe {
            if let Some(removed) = host.as_ref().and_then(|h| h.input.device_removed) {
                removed((*host).input.user, id);
            }
        }
    }

    fn event(&mut self, id: c_int, when_us: i64, kind: u16, code: u16, value: i32) {
        let host = HOST.load(Ordering::Acquire);
        unsafe {
            if let Some(event) = host.as_ref().and_then(|h| h.input.device_event) {
                event((*host).input.user, id, when_us, kind as c_int, code as c_int, value);
            }
        }
    }
}

fn seat_key(id: c_int, key: u32, value: i32) {
    DEVICES.with(|d| {
        if let Some(devices) = d.borrow().as_ref() {
            devices.seat_key(&mut HostSink, id, key, value);
        }
    });
}

fn send_key(code: i32, pressed: bool) {
    let host = HOST.load(Ordering::Acquire);
    if host.is_null() {
        return;
    }
    unsafe {
        if let Some(key) = (*host).input.key {
            key((*host).input.user, code, pressed as c_int);
        }
    }
}

fn repeat_held_key() {
    let due = HELD_KEY.with(|held| match held.get() {
        Some((key, at)) if Instant::now() >= at => {
            held.set(Some((key, Instant::now() + KEY_REPEAT_INTERVAL)));
            Some(key)
        }
        _ => None,
    });
    match due {
        Some(Held::Code(code)) => send_key(code, true),
        Some(Held::Scan(id, key)) => seat_key(id, key, 2),
        None => {}
    }
}

unsafe extern "C" fn host_input_devices(_ctx: Ptr) {
    DEVICES.with(|d| {
        if let Some(devices) = d.borrow_mut().as_mut() {
            devices.scan(&mut HostSink);
        }
    });
}

unsafe fn context<'a>(ctx: Ptr) -> &'a mut Context {
    unsafe { &mut *(ctx as *mut Context) }
}

fn rss() -> String {
    let status = std::fs::read_to_string("/proc/self/status").unwrap_or_default();
    status.lines().find(|l| l.starts_with("VmRSS:")).map(|l| l.split_whitespace().collect::<Vec<_>>().join(" ")).unwrap_or_default()
}

// Dispatches and flushes without a wait. The read of the socket goes through prepare_read, because EGL uses the same connection.
unsafe fn pump(context: &mut Context) {
    unsafe {
        for event in std::mem::take(&mut context.early) {
            on_app_event(&*context.window, event, true);
        }
        match (*context.app).wait(Duration::ZERO) {
            Ok(events) => {
                for event in events {
                    on_app_event(&*context.window, event, false);
                }
            }
            Err(e) => {
                log!("atl: wayland: {e}");
                QUIT.store(true, Ordering::Relaxed);
            }
        }
        for event in (*context.window).events() {
            match event {
                window::Event::Key(key) => on_wayland_key(key.code, key.pressed),
                window::Event::Text(text) => super::keyboard::on_event(text),
                // Tizen waits for a new buffer before reporting Resume after uniconify.
                window::Event::Redraw => crate::backend::composite(),
                _ => {}
            }
        }
    }
}

/// Waits for the launch request, which can have an intent of another app for the first activity.
#[cfg(target_arch = "arm")]
fn first_events(app: &Application) -> (Vec<Event>, Option<String>) {
    let start = Instant::now();
    let mut events = Vec::new();
    while !events.iter().any(|event| matches!(event, Event::AppControl(_))) {
        let remaining = LAUNCH_LIMIT.saturating_sub(start.elapsed());
        if remaining.is_zero() || app.stopped() {
            break;
        }
        match app.wait(remaining) {
            Ok(more) => events.extend(more),
            Err(e) => {
                log!("atl: no launch request: {e}");
                break;
            }
        }
    }
    if events.iter().any(crate::apps::is_restart) {
        crate::restart::clear();
    }
    let intent = events.iter().find_map(crate::apps::intent_of).map(String::from);
    log!("atl: the launch request came after {} ms, with an intent: {}", start.elapsed().as_millis(), intent.is_some());
    // The first activity takes this intent, so the event must not start it again.
    if intent.is_some() {
        for event in events.iter_mut().filter(|event| matches!(event, Event::AppControl(_))) {
            *event = Event::RaiseRequested;
        }
    }
    (events, intent)
}

/// The desktop build gets no launch request.
#[cfg(not(target_arch = "arm"))]
fn first_events(_: &Application) -> (Vec<Event>, Option<String>) {
    (Vec::new(), None)
}

fn on_app_event(window: &Window, event: Event, first: bool) {
    if crate::apps::on_system_event(&event) || crate::memory::on_event(&event) {
        return;
    }
    if let Some(event) = SpeechEvent::from_event(&event) {
        match event {
            SpeechEvent::Tts(event) => crate::speech::on_event(event.clone()),
            SpeechEvent::Stt(event) => crate::speech::on_stt_event(event.clone()),
            _ => {}
        }
        return;
    }
    if let Some(MediaEvent::AudioDeviceConnectionChanged { device, connected }) = MediaEvent::from_event(&event) {
        crate::audio::devices_changed(device, *connected);
        return;
    }
    match SystemEvent::from_event(&event) {
        Some(SystemEvent::VconfChanged(key)) if crate::audio::is_output_key(key) => {
            crate::audio::output_changed();
            return;
        }
        Some(SystemEvent::SystemSettingChanged(SystemSettingsKey::AccessibilityTts)) => {
            crate::system::voice_guide_changed();
            return;
        }
        Some(SystemEvent::InputsChanged) => {
            crate::inputs::changed();
            return;
        }
        Some(SystemEvent::DisplayChanged) => {
            crate::power::on_display_event();
            return;
        }
        Some(SystemEvent::StorageChanged(_)) => {
            crate::system::storages_changed();
            return;
        }
        _ => {}
    }
    if let Some(PackagesEvent::PackageChanged(event)) = PackagesEvent::from_event(&event) {
        crate::apps::on_package_event(event);
        return;
    }
    if let Some(GamepadsEvent::GamepadServiceChanged) = GamepadsEvent::from_event(&event) {
        DEVICES.with(|d| d.borrow().as_ref().map(Devices::pads_changed));
        return;
    }
    let visible = match event {
        Event::Notification { notification, event } => {
            crate::notification::on_event(notification, event);
            return;
        }
        Event::Pause => false,
        Event::Resume => true,
        // A plain wl_shell surface stays behind the other apps, so a launch of the running app must raise it.
        // The compositor shows the first window in place of the launch screen. A raise for the first launch comes late and undoes a Home press.
        Event::AppControl(_) | Event::RaiseRequested => {
            let intent = crate::apps::intent_of(&event);
            log!("lifecycle: launch request, first {first}, with an intent: {}", intent.is_some());
            if !first && let Err(e) = window.activate() {
                log!("lifecycle: activate: {e}");
            }
            match intent {
                // SAFETY: the backend gives a table of valid functions.
                Some(intent) => unsafe { (crate::backend::backend().intent_received)(crate::backend::c_text(intent).as_ptr()) },
                None => crate::apps::on_launch(),
            }
            return;
        }
        _ => return,
    };
    DEVICES.with(|d| d.borrow().as_ref().map(|d| d.set_pads_active(visible)));
    if !visible {
        super::keyboard::on_hidden();
    }
    let host = HOST.load(Ordering::Acquire);
    crate::player::host_visibility(visible);
    crate::apps::set_visible(visible);
    // SAFETY: HOST points to the host of the running atltv_main, and pump runs on its thread.
    if let Some(visibility) = unsafe { host.as_ref() }.and_then(|h| h.visibility) {
        // SAFETY: the backend set the callback before its loop, and it runs on the thread of atltv_main.
        unsafe { visibility(visible.into()) };
    }
}

unsafe extern "C" fn host_prepare(ctx: Ptr) {
    unsafe {
        let context = context(ctx);
        let connection = (*context.window).connection();
        // The thread of the EGL library reads the socket at any time. Without this guard it can take the event that must wake the loop.
        loop {
            pump(context);
            let _ = connection.flush();
            context.read = connection.prepare_read();
            if context.read.is_some() || QUIT.load(Ordering::Relaxed) {
                break;
            }
        }
    }
}

unsafe extern "C" fn host_dispatch(ctx: Ptr, readable: c_int) {
    unsafe {
        let context = context(ctx);
        context.read = None;
        if readable != 0 {
            pump(context);
            let wake = WAKE.load(Ordering::SeqCst);
            if wake >= 0 {
                let mut count = 0u64;
                libc::read(wake, (&mut count as *mut u64).cast(), 8);
            }
        }
        if context.replay_start.is_none() && context.started_file.as_ref().is_some_and(|f| Path::new(f).exists()) {
            log!("input: the replay starts at the media start");
            context.replay_start = Some(Instant::now());
        }
        let elapsed_ms = context.replay_start.map(|s| s.elapsed().as_millis() as u64);
        let host = HOST.load(Ordering::Acquire);
        while let Some((_, event)) = context.replay.get(context.next).filter(|(at, _)| elapsed_ms.is_some_and(|ms| *at <= ms)) {
            context.next += 1;
            let input = &(*host).input;
            match *event {
                Replay::Key(code, down) => {
                    let name = if types_text(code) { "of a text".to_string() } else { code.to_string() };
                    log!("input: replay key {name} {}", if down { "down" } else { "up" });
                    replay_key(code, down);
                }
                Replay::Touch(action, x, y) => {
                    log!("input: replay touch {action} at {x} {y}");
                    if let Some(touch) = input.touch {
                        touch(input.user, action, x, y);
                    }
                }
            }
        }
        DEVICES.with(|d| {
            if let Some(devices) = d.borrow_mut().as_mut() {
                devices.poll(&mut HostSink);
            }
        });
        // after the key events, so a release that waited behind a busy main thread cancels the repeat
        repeat_held_key();
    }
}

unsafe extern "C" fn host_swap(ctx: Ptr) {
    unsafe {
        let context = context(ctx);
        frames::before_swap(context.egl.display().as_ptr(), context.egl.surface().as_ptr());
        let _ = context.egl.swap();
    }
}

unsafe extern "C" fn host_app_swap(_ctx: Ptr, dpy: Ptr, surface: Ptr) {
    frames::before_swap(dpy, surface);
}

unsafe extern "C" fn host_should_quit(ctx: Ptr) -> c_int {
    unsafe {
        let context = context(ctx);
        if context.rss_logged.elapsed() >= Duration::from_secs(60) {
            context.rss_logged = Instant::now();
            log!("atl: {}", rss());
        }
        if QUIT.load(Ordering::Relaxed) {
            return 1;
        }
        // The launcher asks for a quit with this file, and the host ends the process with _exit only if the quit takes too long.
        if context.quit_checked.elapsed() >= Duration::from_millis(200) {
            context.quit_checked = Instant::now();
            if let Some(dir) = Path::new(&context.quit_file).parent().and_then(|d| d.to_str()) {
                art::rotate_log(dir);
            }
            if std::fs::remove_file(&context.quit_file).is_ok() {
                log!("atl: quit by the launcher");
                QUIT.store(true, Ordering::Relaxed);
                return 1;
            }
        }
        let over = context.seconds > 0 && context.start.elapsed() >= Duration::from_secs(context.seconds);
        if over {
            log!("atl: {} seconds are over", context.seconds);
        }
        over as c_int
    }
}
