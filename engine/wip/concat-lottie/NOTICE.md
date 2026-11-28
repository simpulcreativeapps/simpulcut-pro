# Third-party notices for concat-lottie

- **ThorVG** v1.1.4. MIT, "Copyright (c) 2020 - 2026 ThorVG Project".
  - Source: https://github.com/thorvg/thorvg, tag `v1.1.4`, tarball sha256 `efd8162187992d2ab33851a6da1668f05e2b5e725b307b344d2c1bdff44d7b0d`.
  - Built from source by `build.rs` when the `thorvg` feature is on. Copy its `LICENSE` file into THIRD_PARTY_NOTICES verbatim.
- **RapidJSON**, bundled inside ThorVG's Lottie module. MIT, "Copyright (C) 2015 THL A29 Limited, a Tencent company, and Milo Yip".
  - Its licence file ships in the ThorVG tree at `src/modules/lottie/rapidjson`.
- **Fluent Emoji** (planned sticker pack, not in this crate). MIT, "Copyright (c) Microsoft Corporation".
  - Source: https://github.com/microsoft/fluentui-emoji at commit `1ffb34c752ecf5d402f04cfb4b392c77f57c54bc`.
- **Noto Animated Emoji** (planned, owner's decision pending). Google states the licence as CC BY 4.0, which requires an attribution credit; confirm that before shipping.
- **The ten title templates** in `templates/` were written for SimpulCut by `tools/make_templates.py`. They are AGPL-3.0-or-later, like the app.
