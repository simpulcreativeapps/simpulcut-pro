# gl-transitions (ported transitions)

The transitions in `packages/capcraft.gl-*` are WGSL ports of shaders from
gl-transitions (https://github.com/gl-transitions/gl-transitions), commit `e7140d3c7d01c1204bab37470716024b939d2d8a`.
Each original file carries `License: MIT` in its header; the collection's licence follows.

| Package | Original file | Author |
|---|---|---|
| `capcraft.gl-directional-wipe` | `DirectionalWipe.glsl` | gre |
| `capcraft.gl-wave-wipe` | `WaveWipe.glsl` | gre |
| `capcraft.gl-curved-wipe` | `CurvedWipe.glsl` | gre |
| `capcraft.gl-brush-wipe` | `BrushWipe.glsl` | gre |
| `capcraft.gl-spiral-wipe` | `SpiralWipe.glsl` | gre |
| `capcraft.gl-window-slices` | `WindowSlices.glsl` | gre |
| `capcraft.gl-squares-wipe` | `SquaresWipe.glsl` | gre |
| `capcraft.gl-gooey-wipe` | `GooeyWipe.glsl` | gre |
| `capcraft.gl-shutter-wipe` | `ShutterWipe.glsl` | gre |
| `capcraft.gl-zoom-wipe` | `ZoomWipeLeft.glsl` | Handk |
| `capcraft.gl-cross-zoom` | `CrossZoom.glsl` | rectalogic |
| `capcraft.gl-dreamy-zoom` | `DreamyZoom.glsl` | Zeh Fernando |
| `capcraft.gl-simple-zoom` | `SimpleZoom.glsl` | 0gust1 |
| `capcraft.gl-zoom-circles` | `ZoomInCircles.glsl` | dycm8009 |
| `capcraft.gl-warp-speed` | `WarpSpeed.glsl` | gre |
| `capcraft.gl-tunnel` | `Tunnel.glsl` | gre |
| `capcraft.gl-glitch-memories` | `GlitchMemories.glsl` | Gunnar Roth |
| `capcraft.gl-glitch-displace` | `GlitchDisplace.glsl` | Matt DesLauriers |
| `capcraft.gl-vhs-tracking` | `VhsTracking.glsl` | gre |
| `capcraft.gl-tv-static` | `TvStatic.glsl` | Brandon Anzaldi |
| `capcraft.gl-datamosh` | `StripDatamoshGlitch.glsl` | bread |
| `capcraft.gl-pixelize` | `Pixelize.glsl` | gre |
| `capcraft.gl-tv-off` | `TvTurnOff.glsl` | gre |
| `capcraft.gl-pinwheel` | `Pinwheel.glsl` | Mr Speaker |
| `capcraft.gl-kaleidoscope` | `Kaleidoscope.glsl` | nwoeanhinnogaehr |
| `capcraft.gl-bullseyes` | `Bullseyes.glsl` | gre |
| `capcraft.gl-polka-dots` | `PolkaDotsCurtain.glsl` | bobylito |
| `capcraft.gl-random-squares` | `RandomSquares.glsl` | gre |
| `capcraft.gl-honeycomb` | `Honeycomb.glsl` | gre |
| `capcraft.gl-flip` | `SimpleFlip.glsl` | nwoeanhinnogaehr |
| `capcraft.gl-grid-flip` | `GridFlip.glsl` | TimDonselaar |
| `capcraft.gl-book-flip` | `BookFlip.glsl` | hong |
| `capcraft.gl-sphere` | `Sphere.glsl` | gre |
| `capcraft.gl-card-swipe` | `CardSwipe.glsl` | gre |
| `capcraft.gl-inside-cube` | `InsideCube.glsl` | gre |
| `capcraft.gl-lens-flare` | `LensFlare.glsl` | gre |
| `capcraft.gl-light-rays` | `LightRays.glsl` | gre |
| `capcraft.gl-bloom` | `BloomDissolve.glsl` | gre |
| `capcraft.gl-overexposure` | `Overexposure.glsl` | Ben Zhang |
| `capcraft.gl-glow` | `GlowDissolve.glsl` | hjm1fb |
| `capcraft.gl-flash` | `FlashFade.glsl` | gre |
| `capcraft.gl-bokeh` | `BokehDissolve.glsl` | gre |
| `capcraft.gl-cross-warp` | `CrossWarp.glsl` | Eke Péter <peterekepeter@gmail.com> |
| `capcraft.gl-morph` | `Morph.glsl` | paniq |
| `capcraft.gl-water-drop` | `WaterDrop.glsl` | Paweł Płóciennik |
| `capcraft.gl-shockwave` | `Shockwave.glsl` | Gilad Levi, github @Giladx |
| `capcraft.gl-wind` | `Wind.glsl` | gre |
| `capcraft.gl-directional-warp` | `DirectionalWarp.glsl` | pschroen |
| `capcraft.gl-perlin` | `PerlinDissolve.glsl` | Rich Harris |
| `capcraft.gl-burn-through` | `BurnThrough.glsl` | liubailin2020@gmail.com |
| `capcraft.gl-dreamy` | `Dreamy.glsl` | mikolalysenko |
| `capcraft.gl-vortex` | `Vortex.glsl` | gre |

```
MIT License

Copyright (c) 2017-present gl-transitions contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

Note: Individual transitions in the transitions/ directory may have their own
license specified in their file header comments. When no license is specified,
the transition is covered by this MIT license.
```
