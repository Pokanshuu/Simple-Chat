use super::*;
use serde_json::Value;

const MULTISTATUS: &str = r#"<?xml version="1.0" encoding="utf-8"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>/dav/SimpleChat/conversations/</d:href>
    <d:propstat>
      <d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
      <d:status>HTTP/1.1 200 OK</d:status>
    </d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/SimpleChat/conversations/abc123.json</d:href>
    <d:propstat>
      <d:prop>
        <d:resourcetype/>
        <d:getetag>"ETAG-1"</d:getetag>
        <d:getcontentlength>2048</d:getcontentlength>
        <d:getlastmodified>Sun, 29 Nov 2026 02:00:00 GMT</d:getlastmodified>
      </d:prop>
      <d:status>HTTP/1.1 200 OK</d:status>
    </d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/SimpleChat/other/outside.json</d:href>
    <d:propstat>
      <d:prop><d:resourcetype/><d:getetag>"outside"</d:getetag></d:prop>
      <d:status>HTTP/1.1 200 OK</d:status>
    </d:propstat>
  </d:response>
</d:multistatus>"#;

fn entries(xml: &str, base: &str) -> Vec<Value> {
    let raw = parse_multistatus(xml, base).expect("valid xml");
    serde_json::from_str(&raw).unwrap()
}

#[test]
fn parses_entries_under_the_queried_directory_only() {
    let list = entries(MULTISTATUS, "SimpleChat/conversations");
    assert_eq!(list.len(), 1);
    let shard = &list[0];
    assert_eq!(shard["path"], "abc123.json");
    assert_eq!(shard["isDirectory"], false);
    assert_eq!(shard["size"], 2048);
    assert_eq!(shard["etag"], "etag-1");
    assert_eq!(shard["lastModifiedMillis"], 1_795_917_600_000_i64);
}

#[test]
fn skips_non_2xx_propstat() {
    let xml = r#"<d:multistatus xmlns:d="DAV:"><d:response>
        <d:href>/dav/SimpleChat/x.json</d:href>
        <d:propstat><d:prop><d:getetag>"no"</d:getetag></d:prop>
          <d:status>HTTP/1.1 404 Not Found</d:status></d:propstat>
        <d:propstat><d:prop><d:getetag>"yes"</d:getetag></d:prop>
          <d:status>HTTP/1.1 200 OK</d:status></d:propstat>
    </d:response></d:multistatus>"#;
    assert_eq!(entries(xml, "SimpleChat")[0]["etag"], "yes");
}

#[test]
fn parses_namespace_prefixes_other_than_d() {
    let xml = r#"<D:multistatus xmlns:D="DAV:"><D:response>
        <D:href>/root/a.json</D:href>
        <D:propstat><D:prop><D:getetag>"A"</D:getetag></D:prop>
          <D:status>HTTP/1.1 200 OK</D:status></D:propstat>
    </D:response></D:multistatus>"#;
    assert_eq!(entries(xml, "root")[0]["path"], "a.json");
}

#[test]
fn absolute_href_and_encoded_path_are_normalised() {
    let xml = r#"<d:multistatus xmlns:d="DAV:"><d:response>
        <d:href>https://dav.example.com/dav/SimpleChat/%E4%B8%AD%E6%96%87.json</d:href>
        <d:propstat><d:prop><d:resourcetype/></d:prop>
          <d:status>HTTP/1.1 200 OK</d:status></d:propstat>
    </d:response></d:multistatus>"#;
    assert_eq!(entries(xml, "SimpleChat")[0]["path"], "中文.json");
}

#[test]
fn invalid_xml_fails_loudly() {
    assert!(parse_multistatus("<html><d:response", "SimpleChat").is_none());
    assert!(parse_multistatus("", "SimpleChat").is_none());
}

#[test]
fn etag_normalisation() {
    assert_eq!(normalize_dav_etag(Some("\"abc\"")).as_deref(), Some("abc"));
    assert_eq!(
        normalize_dav_etag(Some("W/\"abc\"")).as_deref(),
        Some("abc")
    );
    assert_eq!(
        normalize_dav_etag(Some("  w/ABC  ")).as_deref(),
        Some("abc")
    );
    assert_eq!(normalize_dav_etag(None), None);
    assert_eq!(normalize_dav_etag(Some("  ")), None);
}

#[test]
fn path_helpers() {
    assert_eq!(
        normalize_dav_path("/SimpleChat/conversations/"),
        "SimpleChat/conversations"
    );
    assert_eq!(
        join_dav_path(&["https://host/dav".into(), "x".into()]),
        "https://host/dav/x"
    );
    assert_eq!(
        join_dav_path(&["a/".into(), "/b/".into(), "c".into()]),
        "a/b/c"
    );
    assert_eq!(
        relative_dav_path("/dav/conv/abc.json", "conv").as_deref(),
        Some("abc.json")
    );
    assert_eq!(relative_dav_path("/dav/other/x.json", "conv"), None);
    assert_eq!(
        relative_dav_path("/dav/conv/%E4%B8%AD%E6%96%87.json", "conv").as_deref(),
        Some("中文.json")
    );
    assert_eq!(
        relative_dav_path("https://host/dav/conv/a.json?x=1", "conv").as_deref(),
        Some("a.json")
    );
    assert_eq!(
        decode_join_segments(r#"["a/","/b/","c"]"#).as_deref(),
        Some("a/b/c")
    );
}

#[test]
fn http_date_parsing_tolerates_garbage() {
    assert_eq!(
        parse_http_date_millis("Sun, 29 Nov 2026 02:00:00 GMT"),
        Some(1_795_917_600_000)
    );
    assert_eq!(parse_http_date_millis("not a date"), None);
    assert_eq!(
        parse_http_date_millis("Sun, 31 Feb 2026 02:00:00 GMT"),
        None
    );
    assert_eq!(
        parse_http_date_millis("Mon, 29 Nov 2026 02:00:00 GMT"),
        None
    );
}
