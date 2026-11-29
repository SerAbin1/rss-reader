//! UniFFI surface for Android, modelled on Proton Pass's `proton-pass-mobile`.
//!
//! This crate owns the whole FFI description: typed records, typed errors and
//! one exported function per operation. The core crate stays pure; the only
//! change there is a feature-gated `uniffi::Record`/`uniffi::Error` derive on
//! the types that cross the boundary.
//!
//! `SyncedFeed`, `PairCode` and `FeedAdditions` are mirrored here because the
//! core versions use `usize`/`u64`, which UniFFI maps to `UInt`/`ULong`, while
//! the app works in `Int`/`Long` throughout. The conversions are the whole
//! cost of the typed boundary.

#![allow(non_snake_case)]

use rss_reader_core as core;

pub use rss_reader_core::{Feed, ParsedFeed, Post};
pub use rss_reader_core::reconcile::{RemoteFeed, ReconcilePush, ReconcileResult};

uniffi::setup_scaffolding!();

// --- Mirrored records ---------------------------------------------------------

#[derive(Debug, Clone, uniffi::Record)]
pub struct SyncedFeed {
    pub feedUrl: String,
    pub title: String,
    pub updatedAt: i64,
    pub deletedAt: Option<i64>,
}

impl From<core::sync_state::SyncedFeed> for SyncedFeed {
    fn from(feed: core::sync_state::SyncedFeed) -> Self {
        Self {
            feedUrl: feed.feedUrl,
            title: feed.title,
            updatedAt: feed.updatedAt as i64,
            deletedAt: feed.deletedAt.map(|value| value as i64),
        }
    }
}

impl From<SyncedFeed> for core::sync_state::SyncedFeed {
    fn from(feed: SyncedFeed) -> Self {
        Self {
            feedUrl: feed.feedUrl,
            title: feed.title,
            updatedAt: feed.updatedAt as u64,
            deletedAt: feed.deletedAt.map(|value| value as u64),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PairCode {
    pub expiresAt: i64,
    pub claimedAt: Option<i64>,
}

impl From<PairCode> for core::sync_state::PairCode {
    fn from(code: PairCode) -> Self {
        Self {
            expiresAt: code.expiresAt as u64,
            claimedAt: code.claimedAt.map(|value| value as u64),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FeedAdditions {
    pub added: Vec<Feed>,
    pub alreadySubscribed: i32,
    pub invalid: i32,
}

impl From<core::subscriptions::FeedAdditions> for FeedAdditions {
    fn from(additions: core::subscriptions::FeedAdditions) -> Self {
        Self {
            added: additions.added,
            alreadySubscribed: additions.alreadySubscribed as i32,
            invalid: additions.invalid as i32,
        }
    }
}

impl From<FeedAdditions> for core::subscriptions::FeedAdditions {
    fn from(additions: FeedAdditions) -> Self {
        Self {
            added: additions.added,
            alreadySubscribed: additions.alreadySubscribed as usize,
            invalid: additions.invalid as usize,
        }
    }
}

// --- Feeds and OPML -----------------------------------------------------------

#[uniffi::export]
pub fn parse_feed(xml_text: String, feed_url: String) -> Result<ParsedFeed, core::FeedParseError> {
    core::parse_feed(&xml_text, &feed_url)
}

#[uniffi::export]
pub fn parse_opml(xml_text: String) -> Result<Vec<Feed>, core::OpmlParseError> {
    core::parse_opml(&xml_text)
}

#[uniffi::export]
pub fn write_opml(feeds: Vec<Feed>, title: String) -> String {
    core::write_opml(&feeds, &title)
}

// --- Subscriptions ------------------------------------------------------------

#[uniffi::export]
pub fn normalize_feed_url(raw: String) -> Option<String> {
    core::normalize_feed_url(&raw)
}

#[uniffi::export]
pub fn plan_additions(candidates: Vec<Feed>, existing: Vec<Feed>) -> FeedAdditions {
    core::plan_additions(&candidates, &existing).into()
}

#[uniffi::export]
pub fn describe_import(additions: FeedAdditions) -> String {
    core::describe_import(&additions.into())
}

// --- Read state ---------------------------------------------------------------

#[uniffi::export]
pub fn is_read(published_at: String, last_read_at: Option<String>) -> bool {
    core::is_read(&published_at, last_read_at.as_deref())
}

#[uniffi::export]
pub fn find_first_unread_index(published_at: Vec<String>, last_read_at: Option<String>) -> i64 {
    let refs: Vec<&str> = published_at.iter().map(String::as_str).collect();
    core::find_first_unread_index(&refs, last_read_at.as_deref())
        .map(|index| index as i64)
        .unwrap_or(-1)
}

#[uniffi::export]
pub fn watermark_after_click(
    published_at: Vec<String>,
    last_read_at: Option<String>,
    clicked_index: i64,
) -> Option<String> {
    let refs: Vec<&str> = published_at.iter().map(String::as_str).collect();
    core::watermark_after_click(&refs, last_read_at.as_deref(), clicked_index as usize)
}

#[uniffi::export]
pub fn watermark_after_mark_up_to(last_read_at: Option<String>, published_at: String) -> Option<String> {
    core::watermark_after_mark_up_to(last_read_at.as_deref(), &published_at)
}

#[uniffi::export]
pub fn is_listed(published_at: String, listed_after: Option<String>) -> bool {
    core::is_listed(&published_at, listed_after.as_deref())
}

#[uniffi::export]
pub fn favourite_key(feed_url: String, guid: String) -> String {
    core::favourite_key(&feed_url, &guid)
}

// --- Sync ---------------------------------------------------------------------

#[uniffi::export]
pub fn merge_watermark(a: Option<String>, b: Option<String>) -> Option<String> {
    core::merge_watermark(a.as_deref(), b.as_deref())
}

#[uniffi::export]
pub fn is_pair_code_usable(code: PairCode, now: i64) -> bool {
    core::is_pair_code_usable(&code.into(), now as u64)
}

#[uniffi::export]
pub fn format_pair_code(code: String) -> String {
    core::format_pair_code(&code)
}

#[uniffi::export]
pub fn merge_feeds(a: Vec<SyncedFeed>, b: Vec<SyncedFeed>) -> Vec<SyncedFeed> {
    let a: Vec<core::sync_state::SyncedFeed> = a.into_iter().map(Into::into).collect();
    let b: Vec<core::sync_state::SyncedFeed> = b.into_iter().map(Into::into).collect();
    core::merge_feeds(&a, &b).into_iter().map(Into::into).collect()
}

#[uniffi::export]
pub fn live_feeds(feeds: Vec<SyncedFeed>) -> Vec<Feed> {
    let feeds: Vec<core::sync_state::SyncedFeed> = feeds.into_iter().map(Into::into).collect();
    core::live_feeds(&feeds)
}

#[uniffi::export]
pub fn plan_push(
    personal: Vec<Feed>,
    curated_urls: Vec<String>,
    remote: Vec<RemoteFeed>,
) -> ReconcilePush {
    core::plan_push(&personal, &curated_urls, &remote)
}

#[uniffi::export]
pub fn apply_group(group: Vec<RemoteFeed>, curated_urls: Vec<String>) -> ReconcileResult {
    core::apply_group(&group, &curated_urls)
}

// --- Dates --------------------------------------------------------------------

#[uniffi::export]
pub fn format_post_date(published_at: String, now_millis: i64) -> String {
    let now = chrono::DateTime::<chrono::Utc>::from_timestamp_millis(now_millis)
        .unwrap_or_else(|| chrono::DateTime::<chrono::Utc>::from_timestamp(0, 0).unwrap());
    core::format_post_date(&published_at, now)
}

#[uniffi::export]
pub fn format_full_date(published_at: String) -> String {
    match core::parse_iso_millis(&published_at) {
        Some(millis) => {
            let date = chrono::DateTime::<chrono::Utc>::from_timestamp_millis(millis).unwrap();
            core::format_full_date(date)
        }
        None => published_at,
    }
}

#[uniffi::export]
pub fn iso_from_millis(millis: i64) -> String {
    core::format_iso_millis(millis)
}

#[uniffi::export]
pub fn millis_from_iso(iso: String) -> i64 {
    core::parse_iso_millis(&iso).unwrap_or(-1)
}
