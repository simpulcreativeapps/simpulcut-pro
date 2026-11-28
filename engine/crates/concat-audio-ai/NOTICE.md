# concat-audio-ai: third-party notices

The code in this crate is written for SimpulCut (AGPL-3.0-or-later). It
bundles no model weights; the models below are downloaded on demand and
listed in `THIRD_PARTY_NOTICES.md` when integrated (texts in
INTEGRATION.md §6).

- EBU R128 / ITU-R BS.1770-4 loudness: implemented from the published
  standard (K-weighting coefficients as given in BS.1770-4).
- RBJ biquad formulas: Robert Bristow-Johnson's "Audio EQ Cookbook"
  (public formulas).
- OpenVoice V2 spectrogram parameters: from OpenVoice's `mel_processing.py`
  (MIT, Copyright (c) 2024 MyShell.ai); only the numbers are reused, no code.
