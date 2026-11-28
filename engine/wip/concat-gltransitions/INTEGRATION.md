# concat-gltransitions: integration

These are SimpulCut transition packages ported from the gl-transitions collection (MIT), plus the list and tests that come with them. They are kept outside the engine workspace until they are wired in.

## How the app draws a transition today (why the port is WGSL)

- A transition is a **package** in `engine/crates/concat-effects/packages/<id>/`. It has:
  - `effect.toml`: the manifest, with `kind = "transition"`, its knobs and a `[transition]` table;
  - `effect.wgsl`: a `Params` struct and `fn transition(uv, progress) -> vec4<f32>` reading `from_at(uv)` / `to_at(uv)`;
  - `fixtures.toml`: probes.
- `concat-effects/build.rs` embeds every folder. The catalogue stitches the host's prelude around the body (`TRANSITION_HEAD`) and validates it with naga at load.
- The compositor is wgpu everywhere, Android included (`concat-render`'s `gpu` feature is always on). So the port target is WGSL in this package format.
- Where no GPU runs (the CPU reference, export without a GPU), `concat-render/src/transitions.rs` draws the `[transition] xfade` shape instead. Each port names the nearest one of the `XFADE_NAMES`.

## What `tools/port.py` does

1. Reads each file named in `transitions.toml` from a gl-transitions checkout. It refuses any file whose header lacks `License: MIT`; two files in the collection (InvertedPageCurl, StereoViewer) have no licence line and are never ported.
2. Compiles the GLSL subset to WGSL:
   - It tokenises, parses and resolves names through scopes.
   - Types are mapped to WGSL (with enough type inference to widen scalars and pick overloads), constructors are typed (`vec2(16)` → `vec2<f32>(16)`), GLSL `mod` becomes a floor-remainder, and `atan(y, x)` becomes `atan2`.
   - Ternaries become `select`.
   - Swizzle assignments are expanded per component, because WGSL cannot write `v.rgb`.
   - Parameters are copied to `var`s, because GLSL lets a function write its arguments and WGSL does not.
   - Reserved words are renamed, and module names get a `g_` prefix so they never collide with the host prelude.
3. Flips the picture's y: gl-transitions read pictures with the origin at the bottom-left and the host at the top-left. `uv` is flipped on the way in and every `getFromColor` / `getToColor` flips back. The shader sees exactly the coordinates it was written for.
4. Turns the GLSL `uniform`s (with their `// = default` and `@range` / `@color` comments) into manifest knobs:
   - `float` → float slider;
   - `int` → int stepper;
   - `bool` → toggle;
   - `vec2` → two sliders `<name>_x` / `<name>_y`;
   - `vec3` / `vec4` → colour.
   The `Params` struct follows.
5. Writes `effect.toml` / `effect.wgsl` / `fixtures.toml` per port. The fixtures are probes at progress 0 (the outgoing colour) and 1 (the incoming colour).
6. Writes `src/registry.rs` (the list) and `NOTICE.md` (authors and the MIT text).

Re-run it to regenerate everything:

```
python3 tools/port.py <gl-transitions>/transitions packages transitions.toml <commit>
```

## Steps to wire it in

1. Copy every `packages/capcraft.gl-*` folder into `engine/crates/concat-effects/packages/`. Nothing in Rust names them; the build script embeds them.
2. Run `cargo test -p concat-effects` (load and validation of every built-in). With a GPU or lavapipe, also run `CONCAT_REQUIRE_GPU=1 cargo test -p concat-render every_package_probe_holds`, which runs the start and end probes.
3. Append `NOTICE.md` to `THIRD_PARTY_NOTICES.md` (gl-transitions, MIT, with the authors table).
4. **Kotlin transitions panel.** The panel groups by the manifest's `category`.
   - The new groups are `Shape` and `3D`. The ports also add to the existing `Wipe`, `Zoom`, `Glitch`, `Light` and `Distort`.
   - Category order: Basic, Dissolve, Slide, Wipe, Zoom, Spin, Glitch, Light, Distort, Shape, 3D, Mask, Camera.
   - Within a group, `order` sorts: the built-ins keep 1–49, the ports use 101–179.
   - Every port's knobs appear in the transition's settings sheet the same way the built-ins' do, because they are ordinary `[[param]]`s.
5. **Thumbnails.** Render each port once at build time: two stock frames, progress 0.5, 160×90 WebP, into the app's assets as `transitions/<id>.webp`.
   - The drawing path already exists in `WgpuCompositor::probe_transition`; it needs a textured variant (two pictures rather than two colours).
   - Do this as a small `concat-cli thumbs` subcommand run on the PC, and commit the images.
   - Until then the panel shows its category icon for a port.
6. Remove this wip crate when the folders are in.

## Ported (52)

| Category | Ports |
|---|---|
| Wipe | Soft Wipe, Ocean Wave, Curved Wipe, Brush Stroke, Spiral, Window Slices, Squares Wipe, Gooey, Shutter, Zoom Wipe |
| Zoom | Cross Zoom, Dreamy Zoom, Zoom Through, Zoom Circles, Warp Speed, Tunnel |
| Glitch | Glitch Memories, Glitch Displace, VHS Tracking, TV Static, Datamosh, Pixelate, TV Off |
| Shape | Pinwheel, Kaleidoscope, Bullseyes, Polka Dots, Random Squares, Honeycomb |
| 3D | Flip, Grid Flip, Book Page, Sphere, Card Swipe, Inside Cube |
| Light | Lens Flare, Light Rays, Bloom, Overexposure, Glow, Flash, Bokeh |
| Distort | Cross Warp, Morph, Water Drop, Shockwave, Wind, Warp, Ink Dissolve, Burn Through, Dreamy, Vortex |

Skipped: Hexagonalize (a GLSL `struct`) and Mosaic (a function-like `#define`), which the porter does not compile.

Knob keys are the uniforms' names in lower snake case (`foamColor` → `foam_color`); a uniform named `intensity` (Lens Flare, Light Rays, Bloom, Bokeh, Glow) becomes `power`, because the host reserves `intensity`. GLSL overloads (Datamosh's `hash`) get one WGSL function each, picked by argument types; a scalar passed where GLSL splats it (`clamp(vec, 0.0, 1.0)`, `step(0.5, vec)`) is widened to the vector.

## Risks

- **Working space.** Transitions run in the host's linear working space, while gl-transitions were written for display-encoded colours.
  - Geometry (wipes, flips, warps, zooms) is unaffected.
  - The few that tint or add light (Ocean Wave's water and foam, Lens Flare, Light Rays, Bloom, Glow, Flash, Overexposure, Burn Through) come out somewhat brighter and less saturated than in the gl-transitions gallery.
  - Fix if it matters: wrap those ports' colour constants in a display-to-linear conversion, or add a `space = "display"` option to `[transition]` as format-2 effects have.
- **Transparency.** A few return transparency (Flip shows nothing beside the flipping picture; Sphere and Book Page show it around the page). The compositor draws what is below the clip there, usually the timeline background (black). That is the gl-transitions look.
- **Cost.**
  - Cross Zoom samples both pictures 41 times a pixel, and Bokeh and Bloom loop too. They are fine on a Snapdragon 8 Gen 1 GPU at 1080p, but the slowest on a GLES-only phone.
  - Most of the rest are one or two samples a pixel.
- **Probes cover only the ends.** The middle pixel of two solid colours at progress 0 and 1 proves continuity and that nothing is lost at the ends. It does not prove the in-between frames are right. The thumbnails (step 5), and a look at each on the phone, are the check for those.
