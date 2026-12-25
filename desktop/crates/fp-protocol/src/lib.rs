//! SourceProtocol v1, ported from `shell/lib/core/sp/models.dart` and
//! `shell/lib/core/gateway/gateway_client.dart`.
//!
//! The DTOs are parsed by hand instead of with serde derives: the original is
//! deliberately lenient (a number where a string is expected becomes `""`,
//! `"12"` becomes `12`), and every fallback below mirrors a helper in
//! `models.dart`. Keeping that behavior identical is what lets the shell and a
//! future Rust client read the same gateway responses the same way.

pub mod client;
pub mod model;
pub mod page_types;

pub use client::{GatewayClient, GatewayError};
pub use model::*;
