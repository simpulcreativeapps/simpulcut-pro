// SPDX-License-Identifier: AGPL-3.0-or-later

//! "Describe your edit": a small language model, downloaded on first use and
//! run on the phone, that reads a request in words (Indonesian, English and
//! the other languages Qwen3 knows) and answers with editor steps. The
//! steps are checked here and shown to the person before anything changes.

pub mod catalog;
pub mod llm;
pub mod plan;

pub use catalog::{TIERS, Tier};
pub use llm::{Llm, Stop};
/// What stops a model run from another thread; see [`Llm::stopper`].
pub use ort::session::RunOptions;
pub use plan::{ClipInfo, Context, Plan, Step};

/// The most tokens an answer may run to.
pub const MAX_ANSWER_TOKENS: usize = 256;

/// The most time an answer may take, in seconds.
pub const MAX_ANSWER_SECONDS: u64 = 90;
