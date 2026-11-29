// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer and Concat contributors
// SPDX-FileCopyrightText: 2026 CapCraft contributors

//! The Java VM and the app's context, for the parts of the engine that
//! reach Android's own services through them: the sound device (cpal opens
//! it through `ndk-context`) and FFmpeg's MediaCodec hardware decoders
//! (`av_jni_set_java_vm` / `av_jni_set_android_app_ctx`).
//!
//! The Kotlin bindings load this library through JNA, which never calls
//! `JNI_OnLoad`; so the app also loads it once with `System.loadLibrary`
//! (which does) and then hands its context over through
//! `NativeContext.init`. The only unsafe code in the crate is here: two
//! pointers kept for the life of the process.
#![allow(unsafe_code)]

use std::ffi::{c_int, c_void};
use std::sync::atomic::{AtomicPtr, Ordering};

use jni_sys::{JNI_VERSION_1_6, JNIEnv, JavaVM, jclass, jint, jobject};

unsafe extern "C" {
    fn av_jni_set_java_vm(vm: *mut c_void, log_ctx: *mut c_void) -> c_int;
    fn av_jni_set_android_app_ctx(app_ctx: *mut c_void, log_ctx: *mut c_void) -> c_int;
}

static VM: AtomicPtr<JavaVM> = AtomicPtr::new(std::ptr::null_mut());

/// Called by the system when `System.loadLibrary` loads this library: the
/// Java VM, kept for [`Java_io_github_artcraftandroid_capcraft_NativeContext_init`]
/// and registered immediately with FFmpeg's JNI layer so `h264_mediacodec`
/// and `hevc_mediacodec` hardware decoders can attach to the JVM.
///
/// # Safety
///
/// The system passes a valid JavaVM pointer that lives as long as the
/// process.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn JNI_OnLoad(vm: *mut JavaVM, _reserved: *mut c_void) -> jint {
    VM.store(vm, Ordering::Release);
    if !vm.is_null() {
        unsafe {
            let _ = av_jni_set_java_vm(vm.cast(), std::ptr::null_mut());
        }
        concat_media::hardware::set_thread_attach(attach_current_thread);
    }
    JNI_VERSION_1_6
}

/// Detaches, when its thread ends, a thread [`attach_current_thread`]
/// attached: ART aborts the process if an attached native thread exits
/// without detaching.
struct Attachment {
    vm: *mut JavaVM,
}

impl Drop for Attachment {
    fn drop(&mut self) {
        // SAFETY: the VM lives as long as the process; this runs on the
        // thread that attached, at its end.
        unsafe {
            if let Some(detach) = (**self.vm).DetachCurrentThread {
                detach(self.vm);
            }
        }
    }
}

thread_local! {
    /// This thread's attachment, if [`attach_current_thread`] made one.
    static ATTACHMENT: std::cell::RefCell<Option<Attachment>> = const { std::cell::RefCell::new(None) };
}

/// Attaches the calling thread to the Java VM for the rest of its life
/// (as a daemon, so it never keeps the VM up), unless it already is:
/// FFmpeg's MediaCodec wrapper calls Java on engine worker threads, and a
/// thread attached once and kept attached can never be left with a stale
/// environment by another library attaching and detaching it around a
/// callback. Detached again when the thread ends. Cheap when already done.
pub(crate) fn attach_current_thread() {
    let vm = VM.load(Ordering::Acquire);
    if vm.is_null() {
        return;
    }
    if ATTACHMENT.with(|held| held.borrow().is_some()) {
        return;
    }
    // SAFETY: `vm` is the process's Java VM, valid for its whole life; the
    // out-pointer is a local.
    unsafe {
        let mut env: *mut c_void = std::ptr::null_mut();
        let Some(get_env) = (**vm).GetEnv else { return };
        if get_env(vm, &mut env, JNI_VERSION_1_6) == jni_sys::JNI_OK {
            // attached by someone else (the VM's own thread, or a callback
            // in flight): theirs to detach
            return;
        }
        let Some(attach) = (**vm).AttachCurrentThreadAsDaemon else { return };
        let mut env: *mut c_void = std::ptr::null_mut();
        if attach(vm, &mut env, std::ptr::null_mut()) == jni_sys::JNI_OK {
            ATTACHMENT.with(|held| *held.borrow_mut() = Some(Attachment { vm }));
            log::info!(
                "android: attached engine thread {:?} to the Java VM for MediaCodec",
                std::thread::current().name().unwrap_or("unnamed")
            );
        } else {
            log::warn!("android: could not attach an engine thread to the Java VM");
        }
    }
}

/// `NativeContext.init(context)`: keeps a global reference to the app's
/// context and gives it, with the VM, to `ndk-context` and FFmpeg's
/// MediaCodec JNI bridge. Later calls do nothing.
///
/// # Safety
///
/// Called by the Java VM with a valid environment and a live context object.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_io_github_artcraftandroid_capcraft_NativeContext_init(
    env: *mut JNIEnv,
    _class: jclass,
    context: jobject,
) {
    static DONE: std::sync::Once = std::sync::Once::new();
    let vm = VM.load(Ordering::Acquire);
    if vm.is_null() || env.is_null() || context.is_null() {
        log::warn!("android: no Java VM or context to hand to the engine");
        return;
    }
    DONE.call_once(|| {
        // SAFETY: `env` is the calling thread's environment, valid for this
        // call; the function table it points to is the VM's.
        let global = unsafe {
            match (**env).NewGlobalRef {
                Some(new_global_ref) => new_global_ref(env, context),
                None => std::ptr::null_mut(),
            }
        };
        if global.is_null() {
            log::warn!("android: could not keep the app's context");
            return;
        }
        // SAFETY: both pointers stay valid for the life of the process: the
        // VM is the process's, and the global reference is never deleted.
        unsafe {
            ndk_context::initialize_android_context(vm.cast(), global.cast());
            let vm_rc = av_jni_set_java_vm(vm.cast(), std::ptr::null_mut());
            let ctx_rc = av_jni_set_android_app_ctx(global.cast(), std::ptr::null_mut());
            log::info!(
                "android: context & JVM handed to engine & FFmpeg MediaCodec (vm_rc={vm_rc}, ctx_rc={ctx_rc})"
            );
        }
    });
}
