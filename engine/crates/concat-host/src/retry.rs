// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

//! Trying a request again when it failed in a way networks recover from in
//! seconds; see [`crate::net::get`].

use std::time::Duration;

/// How many times a request is tried in all.
pub const ATTEMPTS: usize = 3;

/// The pauses between tries.
pub const BACKOFF: [Duration; ATTEMPTS - 1] = [Duration::from_millis(500), Duration::from_millis(1500)];

/// `attempt` until it succeeds, fails in a way `retryable` turns down, or
/// [`ATTEMPTS`] are spent; `pause` waits between tries.
pub fn with_retries<T, E>(
    attempt: &dyn Fn() -> Result<T, E>,
    retryable: &dyn Fn(&E) -> bool,
    pause: &dyn Fn(Duration),
) -> Result<T, E> {
    let mut tries = 0;
    loop {
        tries += 1;
        match attempt() {
            Err(error) if tries < ATTEMPTS && retryable(&error) => pause(BACKOFF[tries - 1]),
            other => return other,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::{Cell, RefCell};

    #[derive(Debug, PartialEq)]
    enum Why {
        Dns,
        Status404,
    }

    #[test]
    fn a_passing_failure_is_tried_three_times_with_pauses() {
        let tries = Cell::new(0);
        let pauses = RefCell::new(Vec::new());
        let got: Result<(), Why> = with_retries(
            &|| {
                tries.set(tries.get() + 1);
                Err(Why::Dns)
            },
            &|why| *why == Why::Dns,
            &|pause| pauses.borrow_mut().push(pause),
        );
        assert_eq!(got, Err(Why::Dns));
        assert_eq!(tries.get(), ATTEMPTS);
        assert_eq!(*pauses.borrow(), BACKOFF.to_vec());
    }

    #[test]
    fn a_second_try_that_works_is_the_answer() {
        let tries = Cell::new(0);
        let got = with_retries(
            &|| {
                tries.set(tries.get() + 1);
                if tries.get() == 1 { Err(Why::Dns) } else { Ok(7) }
            },
            &|why| *why == Why::Dns,
            &|_| {},
        );
        assert_eq!(got, Ok(7));
        assert_eq!(tries.get(), 2);
    }

    #[test]
    fn an_answer_is_not_retried() {
        let tries = Cell::new(0);
        let _ = with_retries::<(), Why>(
            &|| {
                tries.set(tries.get() + 1);
                Err(Why::Status404)
            },
            &|why| *why == Why::Dns,
            &|_| {},
        );
        assert_eq!(tries.get(), 1);
    }
}
