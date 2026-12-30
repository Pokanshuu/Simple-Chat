//! WebDAV protocol pure rules: PROPFIND parsing, paths, ETags and HTTP dates
//! (Round 218).

use percent_encoding::percent_decode_str;
use roxmltree::{Document, Node};
use serde_json::{json, Value};

pub fn normalize_dav_path(raw: &str) -> String {
    let mut path = raw.trim();
    if path.starts_with("http://") || path.starts_with("https://") {
        let after_scheme = path.split_once("://").map_or("", |(_, rest)| rest);
        path = after_scheme.split_once('/').map_or("", |(_, rest)| rest);
    }
    path.split('/')
        .filter(|segment| !segment.is_empty())
        .collect::<Vec<_>>()
        .join("/")
}

pub fn join_dav_path(segments: &[String]) -> String {
    segments
        .iter()
        .map(|segment| segment.trim().trim_matches('/'))
        .filter(|segment| !segment.is_empty())
        .collect::<Vec<_>>()
        .join("/")
}

pub fn relative_dav_path(href: &str, base_path: &str) -> Option<String> {
    let mut path = href.trim().to_string();
    if path.starts_with("http://") || path.starts_with("https://") {
        let after_scheme = path.split_once("://").map_or("", |(_, rest)| rest);
        let after_host = after_scheme.split_once('/').map_or("", |(_, rest)| rest);
        path = format!("/{after_host}");
    }
    let path = path.split(['?', '#']).next().unwrap_or("").to_string();
    let decoded = percent_decode_str(&path.replace('+', " "))
        .decode_utf8()
        .map(|value| value.into_owned())
        .unwrap_or_else(|_| path.clone());
    let normalized = normalize_dav_path(&decoded);
    let base = normalize_dav_path(base_path);
    if base.is_empty() {
        return Some(normalized.trim_matches('/').to_string());
    }
    let marker = format!("/{base}/");
    if let Some(index) = normalized.find(&marker) {
        return Some(
            normalized[index + marker.len()..]
                .trim_matches('/')
                .to_string(),
        );
    }
    if normalized == base {
        return Some(String::new());
    }
    if let Some(rest) = normalized.strip_prefix(&format!("{base}/")) {
        return Some(rest.trim_matches('/').to_string());
    }
    if normalized.ends_with(&format!("/{base}")) {
        return Some(String::new());
    }
    None
}

pub fn normalize_dav_etag(raw: Option<&str>) -> Option<String> {
    let mut value = raw.unwrap_or("").trim().to_string();
    if value.is_empty() {
        return None;
    }
    if value.len() >= 2 && value[..2].eq_ignore_ascii_case("w/") {
        value = value[2..].to_string();
    }
    let value = value.trim_matches('"').trim().to_lowercase();
    if value.is_empty() {
        None
    } else {
        Some(value)
    }
}

fn is_leap(year: i64) -> bool {
    (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
}

fn days_in_month(year: i64, month: u32) -> u32 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if is_leap(year) => 29,
        2 => 28,
        _ => 0,
    }
}

fn days_from_civil(year: i64, month: u32, day: u32) -> i64 {
    let year = year - if month <= 2 { 1 } else { 0 };
    let era = if year >= 0 { year } else { year - 399 } / 400;
    let yoe = year - era * 400;
    let mp = month as i64 + if month > 2 { -3 } else { 9 };
    let doy = (153 * mp + 2) / 5 + day as i64 - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

pub fn parse_http_date_millis(raw: &str) -> Option<i64> {
    let text = raw.trim();
    let (weekday, rest) = text.split_once(',')?;
    let weekday = match weekday.trim() {
        "Sun" => 0,
        "Mon" => 1,
        "Tue" => 2,
        "Wed" => 3,
        "Thu" => 4,
        "Fri" => 5,
        "Sat" => 6,
        _ => return None,
    };
    let mut parts = rest.split_whitespace();
    let day: u32 = parts.next()?.parse().ok()?;
    let month = match parts.next()? {
        "Jan" => 1,
        "Feb" => 2,
        "Mar" => 3,
        "Apr" => 4,
        "May" => 5,
        "Jun" => 6,
        "Jul" => 7,
        "Aug" => 8,
        "Sep" => 9,
        "Oct" => 10,
        "Nov" => 11,
        "Dec" => 12,
        _ => return None,
    };
    let year: i64 = parts.next()?.parse().ok()?;
    let time = parts.next()?;
    let mut hms = time.split(':');
    let hour: i64 = hms.next()?.parse().ok()?;
    let minute: i64 = hms.next()?.parse().ok()?;
    let second: i64 = hms.next()?.parse().ok()?;
    if hms.next().is_some() {
        return None;
    }
    let zone = parts.next()?;
    if parts.next().is_some() || !(zone == "GMT" || zone == "UTC") {
        return None;
    }
    if day == 0 || day > days_in_month(year, month) || hour > 23 || minute > 59 || second > 60 {
        return None;
    }
    let days = days_from_civil(year, month, day);
    let actual_weekday = (days.rem_euclid(7) + 4) % 7;
    if actual_weekday != weekday {
        return None;
    }
    Some((days * 86_400 + hour * 3_600 + minute * 60 + second) * 1_000)
}

fn first_descendant<'a, 'input>(node: Node<'a, 'input>, name: &str) -> Option<Node<'a, 'input>> {
    node.descendants()
        .skip(1)
        .find(|child| child.is_element() && child.tag_name().name() == name)
}

fn child_text(node: Node<'_, '_>, name: &str) -> Option<String> {
    first_descendant(node, name)
        .and_then(|child| child.text())
        .map(str::trim)
        .filter(|text| !text.is_empty())
        .map(str::to_string)
}

fn find_prop_stat_ok<'a, 'input>(response: Node<'a, 'input>) -> Option<Node<'a, 'input>> {
    for prop_stat in response
        .descendants()
        .skip(1)
        .filter(|node| node.is_element() && node.tag_name().name() == "propstat")
    {
        let status = child_text(prop_stat, "status").unwrap_or_default();
        if !status.is_empty() && !status.contains(" 200 ") {
            continue;
        }
        return first_descendant(prop_stat, "prop");
    }
    None
}

pub fn parse_multistatus(xml: &str, base_path: &str) -> Option<String> {
    let document = Document::parse(xml).ok()?;
    let base = normalize_dav_path(base_path);
    let mut entries = Vec::new();
    for response in document
        .descendants()
        .filter(|node| node.is_element() && node.tag_name().name() == "response")
    {
        let Some(href) = child_text(response, "href") else {
            continue;
        };
        let Some(path) = relative_dav_path(&href, &base) else {
            continue;
        };
        if path.is_empty() {
            continue;
        }
        let prop = find_prop_stat_ok(response);
        let is_directory = prop
            .and_then(|prop| first_descendant(prop, "resourcetype"))
            .is_some_and(|resource_type| first_descendant(resource_type, "collection").is_some());
        let etag = normalize_dav_etag(prop.and_then(|prop| child_text(prop, "getetag")).as_deref());
        let size = prop
            .and_then(|prop| child_text(prop, "getcontentlength"))
            .and_then(|text| text.trim().parse::<i64>().ok())
            .unwrap_or(0)
            .max(0);
        let modified = prop
            .and_then(|prop| child_text(prop, "getlastmodified"))
            .and_then(|text| parse_http_date_millis(&text));
        entries.push(json!({
            "path": path,
            "etag": etag,
            "isDirectory": is_directory,
            "size": size,
            "lastModifiedMillis": modified,
        }));
    }
    let value: Value = Value::Array(entries);
    serde_json::to_string(&value).ok()
}

pub fn decode_join_segments(json: &str) -> Option<String> {
    let segments: Vec<String> = serde_json::from_str(json).ok()?;
    Some(join_dav_path(&segments))
}

#[cfg(test)]
#[path = "webdav_rules_tests.rs"]
mod tests;
