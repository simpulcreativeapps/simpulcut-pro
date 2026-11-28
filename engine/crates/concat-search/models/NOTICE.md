# Bundled search model

`search-vectors.bin` and `tokenizer.json` come from
[sentence-transformers/static-similarity-mrl-multilingual-v1](https://huggingface.co/sentence-transformers/static-similarity-mrl-multilingual-v1)
at revision `b68f4122911bcffcd6e1f695f2d99cd6788972d8`, licensed Apache-2.0.

- `0_StaticEmbedding/model.safetensors` (sha256 `8245ab78ee71dded845a82d2270fcb9e785b29dad0e1619f69d5390c47d9ba00`,
  105,879 × 1024 f32) was cut to its first 256 dimensions (the model is trained with Matryoshka
  loss, so a prefix is a smaller model) and quantised to int8 with one f32 scale per token:
  `search-vectors.bin` (sha256 `c07e2ba6ed9a0837a3ef86532bb0e9fd9ebebd227a1600581483d1accb7fe6a8`).
  Layout: `SEMB`, u32 version 1, u32 rows, u32 dims, rows × f32 scales, rows × dims i8.
- `0_StaticEmbedding/tokenizer.json` unchanged (sha256 `11aaf894a4ccf3d95e8830e27c0f8152791fbbff2b988e29a265580b86edd216`).

Apache License 2.0: https://www.apache.org/licenses/LICENSE-2.0
