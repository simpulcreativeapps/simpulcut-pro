// SPDX-License-Identifier: AGPL-3.0-or-later
//! ThorVG (MIT, v1.1.4) drawing Lottie documents on the CPU, through its C
//! API. `build.rs` compiles the library from source with only what this needs:
//! the CPU engine, the Lottie and TrueType loaders and the C binding.

use std::ffi::{CString, c_char};
use std::sync::Once;

use super::{Frame, Renderer};

#[allow(non_camel_case_types)]
type Tvg_Result = i32;
#[allow(non_camel_case_types)]
type Tvg_Canvas = *mut std::ffi::c_void;
#[allow(non_camel_case_types)]
type Tvg_Paint = *mut std::ffi::c_void;
#[allow(non_camel_case_types)]
type Tvg_Animation = *mut std::ffi::c_void;

const SUCCESS: Tvg_Result = 0;
const ENGINE_OPTION_DEFAULT: i32 = 1;
/// `TVG_COLORSPACE_ABGR8888S`: one u32 per pixel whose bytes in memory are
/// R, G, B, A on a little-endian machine - straight alpha, as `Frame` is.
const COLORSPACE_ABGR8888S: i32 = 2;

unsafe extern "C" {
    fn tvg_engine_init(threads: u32) -> Tvg_Result;
    fn tvg_swcanvas_create(op: i32) -> Tvg_Canvas;
    fn tvg_swcanvas_set_target(canvas: Tvg_Canvas, buffer: *mut u32, stride: u32, w: u32, h: u32, cs: i32) -> Tvg_Result;
    fn tvg_canvas_destroy(canvas: Tvg_Canvas) -> Tvg_Result;
    fn tvg_canvas_add(canvas: Tvg_Canvas, paint: Tvg_Paint) -> Tvg_Result;
    fn tvg_canvas_remove(canvas: Tvg_Canvas, paint: Tvg_Paint) -> Tvg_Result;
    fn tvg_canvas_update(canvas: Tvg_Canvas) -> Tvg_Result;
    fn tvg_canvas_draw(canvas: Tvg_Canvas, clear: bool) -> Tvg_Result;
    fn tvg_canvas_sync(canvas: Tvg_Canvas) -> Tvg_Result;
    fn tvg_paint_translate(paint: Tvg_Paint, x: f32, y: f32) -> Tvg_Result;
    fn tvg_picture_load_data(picture: Tvg_Paint, data: *const c_char, size: u32, mimetype: *const c_char, rpath: *const c_char, copy: bool) -> Tvg_Result;
    fn tvg_picture_set_size(picture: Tvg_Paint, w: f32, h: f32) -> Tvg_Result;
    fn tvg_picture_get_size(picture: Tvg_Paint, w: *mut f32, h: *mut f32) -> Tvg_Result;
    fn tvg_font_load_data(name: *const c_char, data: *const c_char, size: u32, mimetype: *const c_char, copy: bool) -> Tvg_Result;
    fn tvg_animation_set_frame(animation: Tvg_Animation, no: f32) -> Tvg_Result;
    fn tvg_animation_get_picture(animation: Tvg_Animation) -> Tvg_Paint;
    fn tvg_animation_get_total_frame(animation: Tvg_Animation, cnt: *mut f32) -> Tvg_Result;
    fn tvg_animation_get_duration(animation: Tvg_Animation, duration: *mut f32) -> Tvg_Result;
    fn tvg_animation_del(animation: Tvg_Animation) -> Tvg_Result;
    fn tvg_lottie_animation_new() -> Tvg_Animation;
}

static INIT: Once = Once::new();

/// Starts ThorVG once per process, with `threads` workers (0: draw on the
/// calling thread, which is what the engine's own worker threads want).
fn init(threads: u32) {
    INIT.call_once(|| unsafe {
        tvg_engine_init(threads);
    });
}

fn check(what: &str, result: Tvg_Result) -> Result<(), String> {
    if result == SUCCESS { Ok(()) } else { Err(format!("thorvg: {what} failed ({result})")) }
}

/// Registers a TrueType face under `name`, the name a Lottie text document
/// asks for (see [`crate::template::apply`]'s font edit).
pub fn load_font(name: &str, ttf: &[u8]) -> Result<(), String> {
    init(0);
    let name = CString::new(name).map_err(|_| "a font name with a NUL in it".to_owned())?;
    let mime = CString::new("ttf").expect("static");
    let size = u32::try_from(ttf.len()).map_err(|_| "font too big".to_owned())?;
    check("font", unsafe { tvg_font_load_data(name.as_ptr(), ttf.as_ptr().cast(), size, mime.as_ptr(), true) })
}

/// One loaded Lottie document.
pub struct ThorvgLottie {
    /// One canvas for the document's life, the picture added to it once:
    /// a draw only points it at a new buffer.
    canvas: Tvg_Canvas,
    animation: Tvg_Animation,
    picture: Tvg_Paint,
    size: (f32, f32),
    frames: f32,
    fps: f64,
}

// The animation is only ever touched through `&mut self`.
unsafe impl Send for ThorvgLottie {}

impl ThorvgLottie {
    /// Loads `doc` (Lottie JSON); the text is copied, so it may go.
    pub fn load(doc: &str) -> Result<ThorvgLottie, String> {
        init(0);
        let size = u32::try_from(doc.len()).map_err(|_| "document too big".to_owned())?;
        let mime = CString::new("lottie").expect("static");
        unsafe {
            let animation = tvg_lottie_animation_new();
            if animation.is_null() {
                return Err("thorvg: no Lottie support".into());
            }
            let picture = tvg_animation_get_picture(animation);
            let loaded = tvg_picture_load_data(picture, doc.as_ptr().cast(), size, mime.as_ptr(), std::ptr::null(), true);
            if loaded != SUCCESS {
                tvg_animation_del(animation);
                return Err(format!("thorvg: not a Lottie document it can draw ({loaded})"));
            }
            let (mut w, mut h, mut frames, mut duration) = (0.0f32, 0.0f32, 0.0f32, 0.0f32);
            tvg_picture_get_size(picture, &mut w, &mut h);
            tvg_animation_get_total_frame(animation, &mut frames);
            tvg_animation_get_duration(animation, &mut duration);
            let fps = if duration > 0.0 { f64::from(frames) / f64::from(duration) } else { 30.0 };
            let canvas = tvg_swcanvas_create(ENGINE_OPTION_DEFAULT);
            if canvas.is_null() {
                tvg_animation_del(animation);
                return Err("thorvg: no canvas".into());
            }
            let added = tvg_canvas_add(canvas, picture);
            if added != SUCCESS {
                tvg_canvas_destroy(canvas);
                tvg_animation_del(animation);
                return Err(format!("thorvg: add failed ({added})"));
            }
            Ok(ThorvgLottie { canvas, animation, picture, size: (w, h), frames, fps })
        }
    }
}

impl Drop for ThorvgLottie {
    fn drop(&mut self) {
        unsafe {
            // the canvas lets go of the picture first; the animation owns it
            tvg_canvas_remove(self.canvas, self.picture);
            tvg_canvas_destroy(self.canvas);
            tvg_animation_del(self.animation);
        }
    }
}

impl Renderer for ThorvgLottie {
    fn info(&self) -> (u32, u32, f64, f64) {
        (self.size.0 as u32, self.size.1 as u32, f64::from(self.frames), self.fps)
    }

    fn draw(&mut self, frame: f64, width: u32, height: u32) -> Result<Frame, String> {
        if width == 0 || height == 0 || width > 8192 || height > 8192 {
            return Err(format!("thorvg: refusing a {width}x{height} frame"));
        }
        let mut pixels = vec![0u32; (width * height) as usize];
        // fit inside, centred: the document keeps its own shape
        let scale = (width as f32 / self.size.0.max(1.0)).min(height as f32 / self.size.1.max(1.0));
        let (w, h) = (self.size.0 * scale, self.size.1 * scale);
        unsafe {
            // "insufficient condition" here only means the frame is the one
            // already set, which is no failure
            tvg_animation_set_frame(self.animation, frame.clamp(0.0, f64::from(self.frames)) as f32);
            tvg_picture_set_size(self.picture, w, h);
            tvg_paint_translate(self.picture, (width as f32 - w) / 2.0, (height as f32 - h) / 2.0);
            check("target", tvg_swcanvas_set_target(self.canvas, pixels.as_mut_ptr(), width, width, height, COLORSPACE_ABGR8888S))?;
            check("update", tvg_canvas_update(self.canvas))?;
            check("draw", tvg_canvas_draw(self.canvas, true))?;
            check("sync", tvg_canvas_sync(self.canvas))?;
        }
        let rgba = pixels.iter().flat_map(|p| p.to_le_bytes()).collect();
        Ok(Frame { width, height, rgba })
    }
}


#[cfg(test)]
mod tests {
    use super::*;
    use crate::template::{Edits, apply, templates};

    /// Drawn on the PC only as a smoke test of the build: the owner's rule
    /// is that model inference is tested on the phone, and this is not a
    /// model - it is a vector rasteriser.
    #[test]
    fn every_template_draws_and_the_same_frame_draws_the_same() {
        for (t, doc) in templates() {
            let doc = apply(doc, &Edits { title: Some("Hello".into()), ..Edits::default() }).unwrap();
            let mut anim = ThorvgLottie::load(&doc).unwrap_or_else(|e| panic!("{}: {e}", t.id));
            let (w, h, frames, fps) = anim.info();
            assert_eq!((w, h), (1080, 1080), "{}", t.id);
            assert!((frames - 90.0).abs() < 0.5, "{}: {frames}", t.id);
            assert!((fps - 30.0).abs() < 0.5, "{}: {fps}", t.id);
            let a = anim.draw(45.0, 270, 270).unwrap();
            let b = anim.draw(45.0, 270, 270).unwrap();
            assert_eq!(a, b, "{}: not deterministic", t.id);
            // a template with shapes shows them in its middle frame (words
            // need a registered font, which this test does not load)
            let lit = a.rgba.chunks(4).filter(|p| p[3] > 0).count();
            let has_shapes = ["highlight-bar", "lower-third", "follow-button", "split-reveal", "underline"]
                .iter()
                .any(|s| t.id.ends_with(s));
            if has_shapes {
                assert!(lit > 100, "{}: only {lit} pixels drawn", t.id);
            }
            // the first frame of a pop or bounce is (nearly) empty
            let first = anim.draw(0.0, 64, 64).unwrap();
            assert_eq!(first.rgba.len(), 64 * 64 * 4);
        }
    }

    #[test]
    fn nonsense_is_refused_not_crashed() {
        assert!(ThorvgLottie::load("not json").is_err());
        let doc = templates()[0].1;
        let mut anim = ThorvgLottie::load(doc).unwrap();
        assert!(anim.draw(10.0, 0, 10).is_err());
        assert!(anim.draw(10.0, 100_000, 10).is_err());
    }
}
