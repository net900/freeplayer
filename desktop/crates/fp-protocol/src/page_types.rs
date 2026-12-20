//! The closed registry of page types the shell can render, from
//! `shell/lib/core/sp/page_types.dart` (PRD §5.7.9, §6.6).
//!
//! Sources may not invent new types; unknown types are hidden and logged.

pub const HOME_FEED: &str = "home.feed";
pub const SEARCH: &str = "search";
pub const LIST_RANK: &str = "list.rank";
pub const LIST_NEW: &str = "list.new";
pub const LIST_CATEGORY: &str = "list.category";
pub const DETAIL: &str = "detail";
pub const LIBRARY_HISTORY: &str = "library.history";
pub const LIBRARY_FOLLOW: &str = "library.follow";
pub const LIBRARY_RESERVATIONS: &str = "library.reservations";
pub const LIBRARY_LIKES: &str = "library.likes";
pub const LIBRARY_FAVORITES: &str = "library.favorites";
pub const LIBRARY_DOWNLOADS: &str = "library.downloads";
pub const PLAYER: &str = "player";

pub const ALL: [&str; 13] = [
    HOME_FEED,
    SEARCH,
    LIST_RANK,
    LIST_NEW,
    LIST_CATEGORY,
    DETAIL,
    LIBRARY_HISTORY,
    LIBRARY_FOLLOW,
    LIBRARY_RESERVATIONS,
    LIBRARY_LIKES,
    LIBRARY_FAVORITES,
    LIBRARY_DOWNLOADS,
    PLAYER,
];

pub fn is_known(page_type: &str) -> bool {
    ALL.contains(&page_type)
}

pub fn is_library(page_type: &str) -> bool {
    matches!(
        page_type,
        LIBRARY_HISTORY
            | LIBRARY_FOLLOW
            | LIBRARY_RESERVATIONS
            | LIBRARY_LIKES
            | LIBRARY_FAVORITES
            | LIBRARY_DOWNLOADS
    )
}

/// The value sent in `X-Client-Pages`.
pub fn client_pages_header() -> String {
    ALL.join(",")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn registry_matches_the_dart_list() {
        assert_eq!(ALL.len(), 13);
        assert!(is_known("home.feed"));
        assert!(!is_known("home"));
        assert!(is_library("library.history"));
        assert!(!is_library("detail"));
        assert!(client_pages_header().starts_with("home.feed,search,"));
    }
}
