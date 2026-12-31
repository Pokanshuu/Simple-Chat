//! P1-1 turn-policy composition + public-page URL rule tests.
//!
//! The URL acceptance table below was produced by running the old Kotlin
//! `publicPage` body against the project's actual OkHttp 5.5.0 `HttpUrl` (JBR
//! + cached `okhttp-android` classes). It locks the observable `toString()`
//! and rejection behavior, including IDN/punycode, trailing dots, ports,
//! default-port removal, path/query percent-encoding and fragment removal.

use super::*;
use serde_json::{json, Value};

fn plan(request: Value) -> TurnPolicyPlan {
    turn_tool_policy_plan(&request.to_string()).expect("valid turn policy request")
}

fn q(question: &str) -> Value {
    json!({
        "providerId": "DEEPSEEK",
        "baseUrl": "https://api.deepseek.com",
        "modelId": "deepseek-flash",
        "apiStyle": "ANTHROPIC",
        "apiStyleId": "AUTO",
        "question": question,
    })
}

const PUBLIC_PAGE_CASES: &[(&str, Option<&str>)] = &[
    ("https://example.com", Some("https://example.com/")),
    ("http://example.com", Some("http://example.com/")),
    ("HTTPS://EXAMPLE.COM", Some("https://example.com/")),
    ("HtTp://Example.Com/Path?q=1#frag", Some("http://example.com/Path?q=1")),
    ("ftp://example.com", None),
    ("ws://example.com", None),
    ("example.com", None),
    ("https:/example.com", Some("https://example.com/")),
    ("https:example.com", Some("https://example.com/")),
    ("https:///example.com", Some("https://example.com/")),
    ("//example.com", None),
    (" https://example.com", Some("https://example.com/")),
    ("https://example.com ", Some("https://example.com/")),
    ("\thttps://example.com\n", Some("https://example.com/")),
    ("https://example.com/a b", Some("https://example.com/a%20b")),
    ("https://example.com/a\tb", Some("https://example.com/ab")),
    ("https://user@example.com", None),
    ("https://user:pass@example.com", None),
    ("https://@example.com", Some("https://example.com/")),
    ("https://:@example.com", Some("https://example.com/")),
    ("https://%75ser@example.com", None),
    ("https://example.com#frag", Some("https://example.com/")),
    ("https://example.com?#", Some("https://example.com/?")),
    ("https://example.com?x=1#frag", Some("https://example.com/?x=1")),
    ("https://example.com/?", Some("https://example.com/?")),
    ("https://example.com/#", Some("https://example.com/")),
    ("https://example.com:443/a", Some("https://example.com/a")),
    ("http://example.com:80/a", Some("http://example.com/a")),
    ("https://example.com:80/a", Some("https://example.com:80/a")),
    ("https://example.com:0443/a", Some("https://example.com/a")),
    ("https://example.com:/a", Some("https://example.com/a")),
    ("https://example.com.", Some("https://example.com./")),
    ("https://example.com..", None),
    ("https://EXAMPLE.COM.", Some("https://example.com./")),
    ("https://example.com.:443/a", Some("https://example.com./a")),
    ("https://localhost", None),
    ("https://foo.localhost", None),
    ("https://foo.local", None),
    ("https://foo.internal", None),
    ("https://foo.onion", None),
    ("https://foo.LOCAL", None),
    ("https://foo.local.", None),
    ("https://foo.localhost.", None),
    ("https://a.b.c", Some("https://a.b.c/")),
    ("https://a.b.c.", Some("https://a.b.c./")),
    ("https://a.b.1", None),
    ("https://a.b.c1", Some("https://a.b.c1/")),
    ("https://a.1b", Some("https://a.1b/")),
    ("https://a.b-c", Some("https://a.b-c/")),
    ("https://1.2.3.4", None),
    ("https://[::1]", None),
    ("https://[2001:db8::1]/x", None),
    ("https://example.com:8080/x", Some("https://example.com:8080/x")),
    ("https://example.com:abc/x", None),
    ("https://foo_bar.com", Some("https://foo_bar.com/")),
    ("https://foo-.com", Some("https://foo-.com/")),
    ("https://-foo.com", Some("https://-foo.com/")),
    ("https://foo..com", None),
    ("https://.example.com", None),
    ("https://example..com", None),
    ("https://xn--fsqu00a.com", Some("https://xn--fsqu00a.com/")),
    ("https://例子.测试", Some("https://xn--fsqu00a.xn--0zwm56d/")),
    ("https://例子.com", Some("https://xn--fsqu00a.com/")),
    ("https://例え.テスト", Some("https://xn--r8jz45g.xn--zckzah/")),
    ("https://faß.de", Some("https://xn--fa-hia.de/")),
    ("https://faß.com", Some("https://xn--fa-hia.com/")),
    ("https://ＥＸＡＭＰＬＥ.com", Some("https://example.com/")),
    ("https://ex ample.com", None),
    ("https://example%2ecom", Some("https://example.com/")),
    ("https://%65xample.com", Some("https://example.com/")),
    ("https://example.com%2f", None),
    ("https://example.com/路径?q=中文#片段", Some("https://example.com/%E8%B7%AF%E5%BE%84?q=%E4%B8%AD%E6%96%87")),
    ("https://example.com/(foo)", Some("https://example.com/(foo)")),
    ("https://example.com).", Some("https://example.com)./")),
    ("https://example.com/a(b)c", Some("https://example.com/a(b)c")),
    ("https://example.com/a'b", Some("https://example.com/a'b")),
    ("https://example.com/a\"b", Some("https://example.com/a%22b")),
    ("https://example.com/%zz", Some("https://example.com/%zz")),
    ("https://example.com/a b?c=d e#f g", Some("https://example.com/a%20b?c=d%20e")),
    ("https://example.com/?a=1&b=2", Some("https://example.com/?a=1&b=2")),
    ("https://example.com/?a=1#x#y", Some("https://example.com/?a=1")),
    ("http://example.com\\path", Some("http://example.com/path")),
    ("https:\\\\example.com\\path", Some("https://example.com/path")),
    ("https://example.com\\a", Some("https://example.com/a")),
    ("https://user:pass@example.com:443/x", None),
    ("https://example.com/../a", Some("https://example.com/a")),
    ("https://example.com/a/./b", Some("https://example.com/a/b")),
    ("https://example.com//a", Some("https://example.com//a")),
    ("https://example.com/", Some("https://example.com/")),
    ("https://example.com:65536/", None),
    ("https://example.com:0/", None),
    ("https://example.com:-1/", None),
    ("https://www.example.com", Some("https://www.example.com/")),
    ("https://sub.example.co.uk", Some("https://sub.example.co.uk/")),
    ("https://a.b.c.d.e.f", Some("https://a.b.c.d.e.f/")),
    ("https://1.2.3.4a", Some("https://1.2.3.4a/")),
    ("https://xn--bcher-kva.de", Some("https://xn--bcher-kva.de/")),
    ("https://bücher.de", Some("https://xn--bcher-kva.de/")),
    ("https://BÜCHER.DE", Some("https://xn--bcher-kva.de/")),
    ("https://example。com", Some("https://example.com/")),
    ("https://例子。测试", Some("https://xn--fsqu00a.xn--0zwm56d/")),
    ("https://example.com。", Some("https://example.com./")),
    ("https://example.com:", Some("https://example.com/")),
    ("http://example.com:/a", Some("http://example.com/a")),
    ("https://example.com:000/", None),
    ("https://example.com:00080/a", Some("https://example.com:80/a")),
    ("https://example.com:65535/", Some("https://example.com:65535/")),
    ("https://example.com/a?q=a'b", Some("https://example.com/a?q=a%27b")),
    ("https://example.com/a?q=a\"b", Some("https://example.com/a?q=a%22b")),
    ("https://example.com/a?q=a<b", Some("https://example.com/a?q=a%3Cb")),
    ("https://example.com/a?q=a>b", Some("https://example.com/a?q=a%3Eb")),
    ("https://example.com/a?q=a{b}", Some("https://example.com/a?q=a{b}")),
    ("https://example.com/a?q=a|b", Some("https://example.com/a?q=a|b")),
    ("https://example.com/a?q=a^b", Some("https://example.com/a?q=a^b")),
    ("https://example.com/a?q=a`b", Some("https://example.com/a?q=a`b")),
    ("https://example.com/a?q=a[b]", Some("https://example.com/a?q=a[b]")),
    ("https://example.com/a?q=a\\b", Some("https://example.com/a?q=a\\b")),
    ("https://example.com/a?q=中 文", Some("https://example.com/a?q=%E4%B8%AD%20%E6%96%87")),
    ("https://example.com/a<b", Some("https://example.com/a%3Cb")),
    ("https://example.com/a>b", Some("https://example.com/a%3Eb")),
    ("https://example.com/a{b}", Some("https://example.com/a%7Bb%7D")),
    ("https://example.com/a|b", Some("https://example.com/a%7Cb")),
    ("https://example.com/a^b", Some("https://example.com/a%5Eb")),
    ("https://example.com/a`b", Some("https://example.com/a%60b")),
    ("https://example.com/a[b]", Some("https://example.com/a[b]")),
    ("https://example.com/a%20b", Some("https://example.com/a%20b")),
    ("https://example.com/a%2Fb", Some("https://example.com/a%2Fb")),
    ("https://example.com/a%2fb", Some("https://example.com/a%2fb")),
    ("https://example.com/a+b", Some("https://example.com/a+b")),
    ("https://example.com/a;b", Some("https://example.com/a;b")),
    ("https://example.com/a,b", Some("https://example.com/a,b")),
    ("https://example.com/a:b", Some("https://example.com/a:b")),
    ("https://example.com/a@b", Some("https://example.com/a@b")),
    ("https://example.com/a!b", Some("https://example.com/a!b")),
    ("https://example.com/a$b", Some("https://example.com/a$b")),
    ("https://example.com/a&b", Some("https://example.com/a&b")),
    ("https://example.com/a=b", Some("https://example.com/a=b")),
    ("https://example.com/a~b", Some("https://example.com/a~b")),
    ("https://example.com/a_b", Some("https://example.com/a_b")),
    ("https://example.com/a-b", Some("https://example.com/a-b")),
    ("https://example.com/a.b", Some("https://example.com/a.b")),
    ("https://example.com?q=a'b", Some("https://example.com/?q=a%27b")),
    ("https://example.com/#frag", Some("https://example.com/")),
    ("https://example.com/?x=1#", Some("https://example.com/?x=1")),
    ("https://example.com/?x=1##", Some("https://example.com/?x=1")),
    ("https://example.com/?x=1?y=2", Some("https://example.com/?x=1?y=2")),
    ("https://example.com/%E4%B8%AD", Some("https://example.com/%E4%B8%AD")),
    ("https://example.com/%e4%b8%ad", Some("https://example.com/%e4%b8%ad")),
    ("https://example.com/中", Some("https://example.com/%E4%B8%AD")),
    ("https://example.com/中?q=中", Some("https://example.com/%E4%B8%AD?q=%E4%B8%AD")),
    ("https://example.com/中?q=中#frag", Some("https://example.com/%E4%B8%AD?q=%E4%B8%AD")),
    ("https://example.com/%", Some("https://example.com/%")),
    ("https://example.com/%2", Some("https://example.com/%2")),
    ("https://example.com/?q=%zz", Some("https://example.com/?q=%zz")),
    ("https://example.com/?q=%E4%B8%AD", Some("https://example.com/?q=%E4%B8%AD")),
    ("https://example.com/%00", Some("https://example.com/%00")),
    ("https://example.com/a\u{0}b", Some("https://example.com/a%00b")),
    ("https://exa mple.com", None),
    ("https://example.com/a\nb", Some("https://example.com/ab")),
    ("https://example.com/a\rb", Some("https://example.com/ab")),
    ("https://example.com/a\u{b}b", Some("https://example.com/a%0Bb")),
    ("https://example.com/a\u{c}b", Some("https://example.com/ab")),
    ("https://example.com/a\u{1f}b", Some("https://example.com/a%1Fb")),
    ("https://example.com\t/a", None),
    ("https://example.com\n/a", None),
    ("https://example.com\r/a", None),
    ("https://example.com /a", None),
    ("https://example.com /a", None),
    ("https://example.com　/a", None),
    ("https://example.com:8080", Some("https://example.com:8080/")),
    ("https://example.com:8080/", Some("https://example.com:8080/")),
    ("https://example.com:8080?x=1", Some("https://example.com:8080/?x=1")),
    ("https://example.com:8080#f", Some("https://example.com:8080/")),
    ("http://example.com:443/a", Some("http://example.com:443/a")),
    ("https://user@example.com/", None),
    ("https://user:@example.com/", None),
    ("https://:pass@example.com/", None),
    ("https://%40@example.com/", None),
    ("https://example.com@evil.com/", None),
    ("https://evil.com\\@example.com/", Some("https://evil.com/@example.com/")),
    ("https://evil.com%2f@example.com/", None),
    ("https://example.com@127.0.0.1/", None),
    ("https://example.com../", None),
    ("https://example.com.../", None),
    ("https://.com", None),
    ("https://com.", None),
    ("https://com", None),
    ("https://a.com", Some("https://a.com/")),
    ("https://a.", None),
    ("https://a..", None),
    ("https://a.b.", Some("https://a.b./")),
    ("https://a.b.localhost", None),
    ("https://a.localhost.com", Some("https://a.localhost.com/")),
    ("https://a.local.com", Some("https://a.local.com/")),
    ("https://a.internal.com", Some("https://a.internal.com/")),
    ("https://a.onion.com", Some("https://a.onion.com/")),
    ("https://a.local", None),
    ("https://a.internal", None),
    ("https://a.onion", None),
    ("https://a.localhost", None),
    ("https://local", None),
    ("https://internal", None),
    ("https://onion", None),
    ("https://localhost.com", Some("https://localhost.com/")),
    ("https://例子.中国", Some("https://xn--fsqu00a.xn--fiqs8s/")),
    ("https://中国", None),
    ("https://中国.com", Some("https://xn--fiqs8s.com/")),
    ("https://xn--fiqs8s.com", Some("https://xn--fiqs8s.com/")),
    ("https://XN--FIQS8S.COM", Some("https://xn--fiqs8s.com/")),
    ("https://münchen.de", Some("https://xn--mnchen-3ya.de/")),
    ("https://MÜNCHEN.DE", Some("https://xn--mnchen-3ya.de/")),
    ("https://mañana.com", Some("https://xn--maana-pta.com/")),
    ("https://example.com:443?x=1", Some("https://example.com/?x=1")),
    ("https://example.com:443#f", Some("https://example.com/")),
    ("https://example.com/%2e%2e/a", Some("https://example.com/a")),
    ("https://example.com/a/%2e%2e/b", Some("https://example.com/b")),
    ("https://example.com/a/..", Some("https://example.com/")),
    ("https://example.com/..", Some("https://example.com/")),
    ("https://example.com/.", Some("https://example.com/")),
    ("https://example.com/./", Some("https://example.com/")),
    ("https://example.com//", Some("https://example.com//")),
    ("https://example.com///a", Some("https://example.com///a")),
    ("https://example.com/a//b", Some("https://example.com/a//b")),
    ("https://example.com\\a\\b", Some("https://example.com/a/b")),
    ("https://example.com/a\\b", Some("https://example.com/a/b")),
    ("http:\\\\example.com", Some("http://example.com/")),
    ("https:example.com/a", Some("https://example.com/a")),
    ("https:/example.com/a", Some("https://example.com/a")),
    ("https:////example.com/a", Some("https://example.com/a")),
    ("https://example.com:443\\a", Some("https://example.com/a")),
    ("HTTPS://EXAMPLE.COM/A%2fB?Q=1#F", Some("https://example.com/A%2fB?Q=1")),
    ("https://exa\u{0}mple.com/a", None),
    ("https://example.com/a?q=a\u{0}b", Some("https://example.com/a?q=a%00b")),
    ("\u{0}https://example.com/a", None),
    ("https://example.com/a\u{0}", Some("https://example.com/a%00")),
    ("https://example.com/a\u{1}b", Some("https://example.com/a%01b")),
    ("https://exa\u{1}mple.com/a", None),
    ("https://example.com/a?q=a\u{1}b", Some("https://example.com/a?q=a%01b")),
    ("\u{1}https://example.com/a", None),
    ("https://example.com/a\u{1}", Some("https://example.com/a%01")),
    ("https://example.com/a\u{8}b", Some("https://example.com/a%08b")),
    ("https://exa\u{8}mple.com/a", None),
    ("https://example.com/a?q=a\u{8}b", Some("https://example.com/a?q=a%08b")),
    ("\u{8}https://example.com/a", None),
    ("https://example.com/a\u{8}", Some("https://example.com/a%08")),
    ("https://exa\tmple.com/a", None),
    ("https://example.com/a?q=a\tb", Some("https://example.com/a?q=ab")),
    ("\thttps://example.com/a", Some("https://example.com/a")),
    ("https://example.com/a\t", Some("https://example.com/a")),
    ("https://exa\u{b}mple.com/a", None),
    ("https://example.com/a?q=a\u{b}b", Some("https://example.com/a?q=a%0Bb")),
    ("\u{b}https://example.com/a", None),
    ("https://example.com/a\u{b}", Some("https://example.com/a%0B")),
    ("https://exa\u{c}mple.com/a", None),
    ("https://example.com/a?q=a\u{c}b", Some("https://example.com/a?q=ab")),
    ("\u{c}https://example.com/a", Some("https://example.com/a")),
    ("https://example.com/a\u{c}", Some("https://example.com/a")),
    ("https://exa\rmple.com/a", None),
    ("https://example.com/a?q=a\rb", Some("https://example.com/a?q=ab")),
    ("\rhttps://example.com/a", Some("https://example.com/a")),
    ("https://example.com/a\r", Some("https://example.com/a")),
    ("https://exa\u{1f}mple.com/a", None),
    ("https://example.com/a?q=a\u{1f}b", Some("https://example.com/a?q=a%1Fb")),
    ("\u{1f}https://example.com/a", None),
    ("https://example.com/a\u{1f}", Some("https://example.com/a%1F")),
    ("https://exa mple.com/a", None),
    ("https://example.com/a?q=a b", Some("https://example.com/a?q=a%20b")),
    (" https://example.com/a", Some("https://example.com/a")),
    ("https://example.com/a ", Some("https://example.com/a")),
    ("https://example.com/a\u{7f}b", Some("https://example.com/a%7Fb")),
    ("https://exa\u{7f}mple.com/a", None),
    ("https://example.com/a?q=a\u{7f}b", Some("https://example.com/a?q=a%7Fb")),
    ("\u{7f}https://example.com/a", None),
    ("https://example.com/a\u{7f}", Some("https://example.com/a%7F")),
    ("https://example.com/a b", Some("https://example.com/a%C2%A0b")),
    ("https://exa mple.com/a", None),
    ("https://example.com/a?q=a b", Some("https://example.com/a?q=a%C2%A0b")),
    (" https://example.com/a", None),
    ("https://example.com/a ", Some("https://example.com/a%C2%A0")),
    ("https://example.com/a　b", Some("https://example.com/a%E3%80%80b")),
    ("https://exa　mple.com/a", None),
    ("https://example.com/a?q=a　b", Some("https://example.com/a?q=a%E3%80%80b")),
    ("　https://example.com/a", None),
    ("https://example.com/a　", Some("https://example.com/a%E3%80%80")),
    ("https://example.com:80\t/a", None),
    ("https://example.com:80\n/a", None),
    ("https://example.com:80\r/a", None),
    ("https://example.com\u{c}/a", None),
    ("https://example.com:80\u{c}/a", None),
    ("https://example.com\u{b}/a", None),
    ("https://example.com:80\u{b}/a", None),
    ("https://example.com/a|b|c?q=a|b|c#f|g", Some("https://example.com/a%7Cb%7Cc?q=a|b|c")),
    ("https://example.com/a%7Cb", Some("https://example.com/a%7Cb")),
    ("https://example.com/a%7cb", Some("https://example.com/a%7cb")),
    ("https://example.com/a?q=a%27b", Some("https://example.com/a?q=a%27b")),
    ("https://example.com/a\\b?q=a\\b", Some("https://example.com/a/b?q=a\\b")),
    ("https://exa\\mple.com/a", None),
];

#[test]
fn public_page_matches_okhttp_oracle_table() {
    let mut mismatches = Vec::new();
    for (raw, expected) in PUBLIC_PAGE_CASES {
        let actual = public_page(raw);
        if actual.as_deref() != *expected {
            mismatches.push(format!("raw={raw:?} expected={expected:?} actual={actual:?}"));
        }
    }
    assert!(mismatches.is_empty(), "{}", mismatches.join("\n"));
}

#[test]
fn public_page_length_limit_is_utf16_units_and_inclusive() {
    let prefix = "https://example.com/";
    let ascii_2048 = format!("{prefix}{}", "a".repeat(2048 - prefix.len()));
    assert_eq!(ascii_2048.encode_utf16().count(), 2048);
    assert_eq!(public_page(&ascii_2048).as_deref(), Some(ascii_2048.as_str()));
    let ascii_2049 = format!("{ascii_2048}a");
    assert_eq!(ascii_2049.encode_utf16().count(), 2049);
    assert_eq!(public_page(&ascii_2049), None);

    // Non-BMP characters are two UTF-16 code units in `String.length`, so the
    // limit is reached with 1014 emoji (20 + 2028 = 2048 units).
    let emoji_2048 = format!("{prefix}{}", "😀".repeat((2048 - prefix.len()) / 2));
    assert_eq!(emoji_2048.encode_utf16().count(), 2048);
    assert!(public_page(&emoji_2048).is_some());
    let emoji_2050 = format!("{emoji_2048}😀");
    assert_eq!(emoji_2050.encode_utf16().count(), 2050);
    assert_eq!(public_page(&emoji_2050), None);
}

#[test]
fn readable_urls_take_six_matches_before_filtering_and_trim_trailing_punctuation() {
    let question = concat!(
        "https://a.example.com/x). ",
        "https://b.example.com/y） ",
        "https://c.example.com/z， ",
        "https://d.example.com/1。 ",
        "https://e.example.com/2) ",
        "https://f.example.com/3） ",
        "https://g.example.com/4",
    );
    assert_eq!(
        readable_page_urls(question),
        vec![
            "https://a.example.com/x",
            "https://b.example.com/y",
            "https://c.example.com/z",
            "https://d.example.com/1",
            "https://e.example.com/2",
            "https://f.example.com/3",
        ]
    );

    // `take(6)` happens before mapNotNull: six invalid tokens hide the 7th.
    let invalid_first = concat!(
        "https://localhost/1 https://localhost/2 https://localhost/3 ",
        "https://localhost/4 https://localhost/5 https://localhost/6 ",
        "https://good.example.com/x",
    );
    assert!(readable_page_urls(invalid_first).is_empty());

    // Only punctuation from the TurnToolPolicy trim set is removed.
    let punctuation = "https://a.example.com/x! https://b.example.com/y] https://c.example.com/z;";
    assert_eq!(
        readable_page_urls(punctuation),
        vec![
            "https://a.example.com/x!",
            "https://b.example.com/y]",
            "https://c.example.com/z;",
        ]
    );
}

#[test]
fn readable_urls_dedupe_in_first_occurrence_order() {
    let question = concat!(
        "https://b.example.com/2 https://a.example.com/1#frag ",
        "https://B.EXAMPLE.COM/2 https://A.example.com/1 ",
        "https://c.example.com/3",
    );
    assert_eq!(
        readable_page_urls(question),
        vec![
            "https://b.example.com/2",
            "https://a.example.com/1",
            "https://c.example.com/3",
        ]
    );
}

#[test]
fn web_candidate_urls_use_search_augmentation_regex_and_trim_set() {
    // `explicitWebLink` excludes both `)` and `）` (plus `"`) from the token and
    // only trims `.,。，`; no closing paren reaches `public_page`.
    let text = concat!(
        "https://a.example.com/x） ",
        "https://b.example.com/y\" ",
        "https://c.example.com/z) ",
        "https://d.example.com/1。 ",
        "https://e.example.com/2, ",
        "https://f.example.com/3. ",
        "https://g.example.com/4",
    );
    assert_eq!(
        web_candidate_urls(text),
        vec![
            "https://a.example.com/x",
            "https://b.example.com/y",
            "https://c.example.com/z",
            "https://d.example.com/1",
            "https://e.example.com/2",
            "https://f.example.com/3",
        ]
    );
    // Candidate collection is deduped like `candidates.putIfAbsent`.
    assert_eq!(
        web_candidate_urls("https://a.example.com/x https://a.example.com/x#frag"),
        vec!["https://a.example.com/x"]
    );
}

#[test]
fn official_flash_defaults_aliases_and_provider_fallbacks() {
    // Blank base -> provider default; old official alias -> wire id; all fields
    // match the pre-migration Kotlin composition.
    let p = plan(json!({
        "providerId": "DEEPSEEK", "baseUrl": "", "modelId": "deepseek-v4.1-flash",
        "apiStyle": "ANTHROPIC", "apiStyleId": "AUTO", "question": "你好",
    }));
    assert_eq!(p.api_style, "ANTHROPIC");
    assert_eq!(p.base_url, "https://api.deepseek.com");
    assert_eq!(p.wire_model_id, "deepseek-flash");
    assert_eq!(p.image_intent, "NONE");
    assert_eq!(p.native_image_adapter, None);
    assert!(!p.image_route_available);
    assert!(!p.native_gemini_turn);
    assert!(!p.automatic_search);
    assert!(!p.image_tool_enabled);
    assert_eq!(p.search_route, "FLASH_NATIVE");
    assert!(p.official_deepseek);
    assert!(p.official_flash);
    assert!(p.flash_extensions);
    assert!(!p.has_url);
    assert!(p.readable_page_urls.is_empty());
    assert!(p.allow_client_session);

    // Old alias is only rewritten on the official DeepSeek endpoint.
    let custom = plan(json!({
        "providerId": "CUSTOM", "baseUrl": "https://gw.example/v1",
        "modelId": "deepseek-v4.1-flash", "apiStyle": "ANTHROPIC", "question": "",
    }));
    assert_eq!(custom.wire_model_id, "deepseek-v4.1-flash");
    assert!(!custom.official_deepseek);
    assert!(!custom.official_flash);
    assert!(!custom.flash_extensions);
    assert_eq!(custom.search_route, "UNAVAILABLE");

    // Invalid provider id falls back to DEEPSEEK (old `runCatching`).
    let bogus = plan(json!({
        "providerId": "BOGUS", "baseUrl": "  ", "modelId": "m",
        "apiStyle": "OPENAI", "question": "",
    }));
    assert_eq!(bogus.base_url, "https://api.deepseek.com");
    assert!(bogus.official_deepseek);
    assert!(!bogus.official_flash);
    assert_eq!(bogus.search_route, "UNAVAILABLE");

    // OpenCode Go default base; Custom has no default base.
    let opencode = plan(json!({
        "providerId": "OPENCODE_GO", "baseUrl": "", "modelId": "deepseek-v4.1-flash",
        "apiStyle": "OPENAI", "question": "",
    }));
    assert_eq!(opencode.base_url, "https://opencode.ai/zen/go/v1");
    assert_eq!(opencode.wire_model_id, "deepseek-v4.1-flash");
    assert_eq!(opencode.search_route, "UNAVAILABLE");
    let custom_blank = plan(json!({
        "providerId": "CUSTOM", "baseUrl": "", "modelId": "m", "apiStyle": "OPENAI", "question": "",
    }));
    assert_eq!(custom_blank.base_url, "");
    assert_eq!(custom_blank.search_route, "UNAVAILABLE");

    // Non-default official port is not the official endpoint.
    let port = plan(json!({
        "providerId": "DEEPSEEK", "baseUrl": "https://api.deepseek.com:8443",
        "modelId": "deepseek-flash", "apiStyle": "ANTHROPIC", "question": "",
    }));
    assert!(!port.official_deepseek);
    assert!(!port.official_flash);
    assert!(!port.flash_extensions);
    assert_eq!(port.search_route, "UNAVAILABLE");
}

#[test]
fn native_adapter_uses_route_resolved_style_not_the_explicit_api_style() {
    // `resolvedRoute.resolvedApiStyle` comes from `apiStyleId` + base URL;
    // `automaticSearch`/`searchRoute` use the explicit `apiStyle` argument.
    let responses_style = plan(json!({
        "providerId": "CUSTOM", "baseUrl": "https://api.openai.com/v1", "modelId": "gpt-5.4",
        "apiStyle": "ANTHROPIC", "apiStyleId": "OPENAI_RESPONSES",
        "imageGenApi": {"nativeResponsesEnabled": true},
        "question": "你好",
    }));
    assert_eq!(responses_style.api_style, "ANTHROPIC");
    assert_eq!(responses_style.native_image_adapter.as_deref(), Some("RESPONSES"));
    assert!(responses_style.image_route_available);
    assert!(responses_style.image_tool_enabled);
    assert!(!responses_style.automatic_search);
    // The explicit ANTHROPIC style is not an OpenAI search style.
    assert_eq!(responses_style.search_route, "UNAVAILABLE");

    // Same request with AUTO: `/v1` resolves to OPENAI, so no native adapter.
    let auto_style = plan(json!({
        "providerId": "CUSTOM", "baseUrl": "https://api.openai.com/v1", "modelId": "gpt-5.4",
        "apiStyle": "OPENAI_RESPONSES", "apiStyleId": "AUTO",
        "imageGenApi": {"nativeResponsesEnabled": true},
        "question": "你好",
    }));
    assert_eq!(auto_style.native_image_adapter, None);
    assert!(!auto_style.image_route_available);
    assert!(!auto_style.image_tool_enabled);
    assert_eq!(auto_style.search_route, "RESPONSES_NATIVE");
}

#[test]
fn automatic_search_follows_live_style_and_model() {
    let automatic = plan(json!({
        "providerId": "CUSTOM", "baseUrl": "https://api.openai.com/v1",
        "modelId": "gpt-5-search-api", "apiStyle": "OPENAI",
        "imageGenApi": {"enabled": true, "modelId": "img"},
        "question": "你好",
    }));
    assert!(automatic.automatic_search);
    assert_eq!(automatic.search_route, "AUTOMATIC");
    assert!(automatic.image_route_available);
    assert!(!automatic.image_tool_enabled);
    assert!(!automatic.official_deepseek);
    assert!(!automatic.official_flash);

    // Same model under Responses is no longer automatic; an independent image
    // API is exposed again and the model has no native Responses search route.
    let responses = plan(json!({
        "providerId": "CUSTOM", "baseUrl": "https://api.openai.com/v1",
        "modelId": "gpt-5-search-api", "apiStyle": "OPENAI_RESPONSES",
        "imageGenApi": {"enabled": true, "modelId": "img"},
        "question": "你好",
    }));
    assert!(!responses.automatic_search);
    assert_eq!(responses.search_route, "UNAVAILABLE");
    assert!(responses.image_tool_enabled);

    // Manual switch routes: Responses-native model.
    let manual = plan(json!({
        "providerId": "CUSTOM", "baseUrl": "https://api.openai.com/v1",
        "modelId": "gpt-5.4", "apiStyle": "OPENAI_RESPONSES",
        "question": "你好",
    }));
    assert!(!manual.automatic_search);
    assert_eq!(manual.search_route, "RESPONSES_NATIVE");
    assert!(!manual.image_tool_enabled);

    // Non-official host with the same model is not automatic.
    let gateway = plan(json!({
        "providerId": "CUSTOM", "baseUrl": "https://gw.example/v1",
        "modelId": "gpt-5-search-api", "apiStyle": "OPENAI", "question": "你好",
    }));
    assert!(!gateway.automatic_search);
    assert_eq!(gateway.search_route, "UNAVAILABLE");
}

#[test]
fn independent_search_gate_uses_configured_api_and_key_mode() {
    let base = json!({
        "providerId": "CUSTOM", "baseUrl": "https://gateway.example/v1",
        "modelId": "custom-model", "apiStyle": "ANTHROPIC",
        "imageGenApi": {"enabled": true, "modelId": "img"},
        "searchApi": {"enabled": true, "reuseChatKey": true, "baseUrl": "https://gateway.example/v1"},
        "question": "你好",
    });
    let with_chat_key = plan({
        let mut request = base.clone();
        request["chatKeyPresent"] = json!(true);
        request
    });
    assert_eq!(with_chat_key.search_route, "INDEPENDENT");
    assert!(with_chat_key.image_tool_enabled);
    assert!(!with_chat_key.automatic_search);

    // Reusing the chat key requires a chat key; an encrypted key is not used.
    let no_chat_key = plan({
        let mut request = base.clone();
        request["chatKeyPresent"] = json!(false);
        request["encryptedKeyPresent"] = json!(true);
        request
    });
    assert_eq!(no_chat_key.search_route, "UNAVAILABLE");

    // Dedicated encrypted key mode uses the encrypted-key presence flag.
    let dedicated = plan({
        let mut request = base.clone();
        request["searchApi"]["reuseChatKey"] = json!(false);
        request["encryptedKeyPresent"] = json!(true);
        request
    });
    assert_eq!(dedicated.search_route, "INDEPENDENT");
    let dedicated_missing = plan({
        let mut request = base.clone();
        request["searchApi"]["reuseChatKey"] = json!(false);
        request["chatKeyPresent"] = json!(true);
        request
    });
    assert_eq!(dedicated_missing.search_route, "UNAVAILABLE");

    // Disabled search API never becomes independent even with both keys.
    let disabled = plan({
        let mut request = base.clone();
        request["searchApi"]["enabled"] = json!(false);
        request["chatKeyPresent"] = json!(true);
        request["encryptedKeyPresent"] = json!(true);
        request
    });
    assert_eq!(disabled.search_route, "UNAVAILABLE");

    // A blank search path is not a configured search API.
    let blank_path = plan({
        let mut request = base.clone();
        request["searchApi"]["searchPath"] = json!("");
        request["chatKeyPresent"] = json!(true);
        request
    });
    assert_eq!(blank_path.search_route, "UNAVAILABLE");
}

#[test]
fn official_flash_search_route_matrix_with_image_tool_and_independent_search() {
    let flash = |question: &str, image: bool, independent: bool, image_allowed: bool| {
        plan(json!({
            "providerId": "DEEPSEEK", "baseUrl": "https://api.deepseek.com",
            "modelId": "deepseek-flash", "apiStyle": "ANTHROPIC",
            "imageGenApi": {"enabled": image, "modelId": if image { "img" } else { "" }},
            "searchApi": {"enabled": independent, "reuseChatKey": true, "baseUrl": ""},
            "chatKeyPresent": independent,
            "imageGenerationAllowed": image_allowed,
            "question": question,
        }))
    };

    // No image route -> no image tool -> FLASH_NATIVE even on an image request.
    let no_image = flash("帮我生成一张图片", false, false, true);
    assert_eq!(no_image.image_intent, "CREATE");
    assert!(!no_image.image_tool_enabled);
    assert_eq!(no_image.search_route, "FLASH_NATIVE");
    assert!(no_image.official_flash);

    // Image API configured -> image tool exposed on a text turn -> FLASH_BRIDGE.
    let bridge = flash("你好", true, false, true);
    assert!(bridge.image_route_available);
    assert!(bridge.image_tool_enabled);
    assert_eq!(bridge.search_route, "FLASH_BRIDGE");
    assert!(bridge.official_flash);

    // Independent search available -> image tool keeps INDEPENDENT.
    let independent = flash("你好", true, true, true);
    assert_eq!(independent.search_route, "INDEPENDENT");
    assert!(independent.official_flash);

    // Frozen image_generation gate removes image tool -> back to FLASH_NATIVE.
    let frozen = flash("你好", true, true, false);
    assert!(!frozen.image_tool_enabled);
    assert_eq!(frozen.search_route, "FLASH_NATIVE");
}

#[test]
fn native_gemini_and_independent_image_api_rules() {
    let route = |question: &str, allow: bool, image_allowed: bool| {
        json!({
            "providerId": "CUSTOM", "baseUrl": "https://gateway.example/v1",
            "modelId": "gemini-2.5-flash-image", "apiStyle": "ANTHROPIC",
            "imageGenApi": {"nativeResponsesEnabled": true},
            "allowClientTools": allow, "imageGenerationAllowed": image_allowed,
            "question": question,
        })
    };

    // Image turn selects native Gemini and suppresses the client image function.
    let image_turn = plan(route("帮我生成一张图片", true, true));
    assert_eq!(image_turn.image_intent, "CREATE");
    assert_eq!(image_turn.native_image_adapter.as_deref(), Some("GEMINI"));
    assert!(image_turn.image_route_available);
    assert!(image_turn.native_gemini_turn);
    assert!(!image_turn.image_tool_enabled);
    assert_eq!(image_turn.search_route, "UNAVAILABLE");

    // Plain text turn exposes the image function for the model to decide.
    let text_turn = plan(route("你好", true, true));
    assert_eq!(text_turn.image_intent, "NONE");
    assert_eq!(text_turn.native_image_adapter.as_deref(), Some("GEMINI"));
    assert!(!text_turn.native_gemini_turn);
    assert!(text_turn.image_tool_enabled);

    // G11: the frozen image_generation gate now suppresses nativeGeminiTurn too;
    // a denied image turn falls through to the normal text flow (no direct call,
    // no client image tool).
    let frozen = plan(route("帮我生成一张图片", true, false));
    assert!(!frozen.native_gemini_turn);
    assert!(!frozen.image_tool_enabled);

    // allowClientTools=false turns the intent into NONE and disables tools.
    let no_tools = plan(route("帮我生成一张图片", false, true));
    assert_eq!(no_tools.image_intent, "NONE");
    assert!(!no_tools.native_gemini_turn);
    assert!(!no_tools.image_tool_enabled);
    assert!(!no_tools.allow_client_session);
    assert_eq!(no_tools.search_route, "UNAVAILABLE");

    // Edit intent requires a reference (attached image or previous image).
    let edit_attached = plan({
        let mut request = route("把这张图改成水彩风格", true, true);
        request["hasAttachedImages"] = json!(true);
        request
    });
    assert_eq!(edit_attached.image_intent, "EDIT");
    let edit_previous = plan({
        let mut request = route("把这张图改成水彩风格", true, true);
        request["hasPreviousGeneratedImage"] = json!(true);
        request
    });
    assert_eq!(edit_previous.image_intent, "EDIT");
    let edit_without_reference = plan(route("把这张图改成水彩风格", true, true));
    assert_eq!(edit_without_reference.image_intent, "NONE");

    // Capability questions expose the model-decided tool but are not image turns.
    let capability = plan(route("你能生图吗", true, true));
    assert_eq!(capability.image_intent, "CAPABILITY");
    assert!(!capability.native_gemini_turn);
    assert!(capability.image_tool_enabled);
}

#[test]
fn independent_image_api_availability_and_blank_model_rules() {
    let make = |model_id: &str, enabled: bool| {
        plan(json!({
            "providerId": "CUSTOM", "baseUrl": "https://gateway.example/v1",
            "modelId": "custom-model", "apiStyle": "OPENAI",
            "imageGenApi": {"enabled": enabled, "modelId": model_id, "nativeResponsesEnabled": true},
            "question": "你好",
        }))
    };
    let configured = make("image-model", true);
    assert!(configured.image_route_available);
    assert!(configured.image_tool_enabled);
    assert_eq!(configured.native_image_adapter, None);
    assert!(!configured.native_gemini_turn);

    // Native adapter is disabled while the independent API is enabled.
    let gemini_via_api = plan(json!({
        "providerId": "CUSTOM", "baseUrl": "https://gateway.example/v1",
        "modelId": "gemini-2.5-flash-image", "apiStyle": "ANTHROPIC",
        "imageGenApi": {"enabled": true, "modelId": "image-model", "nativeResponsesEnabled": true},
        "question": "帮我生成一张图片",
    }));
    assert_eq!(gemini_via_api.native_image_adapter, None);
    assert!(!gemini_via_api.native_gemini_turn);
    assert!(gemini_via_api.image_tool_enabled);

    // A blank image model id means the independent route is not available.
    let blank_model = make("   ", true);
    assert!(!blank_model.image_route_available);
    assert!(!blank_model.image_tool_enabled);
    let disabled = make("image-model", false);
    assert!(!disabled.image_route_available);
    assert!(!disabled.image_tool_enabled);
}

#[test]
fn question_urls_flow_into_policy_fields() {
    let question = concat!(
        "https://a.example.com/1 https://b.example.com/2 https://c.example.com/3 ",
        "https://d.example.com/4 https://e.example.com/5 https://f.example.com/6 ",
        "https://g.example.com/7",
    );
    let p = plan(q(question));
    assert!(p.has_url);
    assert_eq!(
        p.readable_page_urls,
        vec![
            "https://a.example.com/1",
            "https://b.example.com/2",
            "https://c.example.com/3",
            "https://d.example.com/4",
            "https://e.example.com/5",
            "https://f.example.com/6",
        ]
    );
    assert_eq!(p.image_intent, "NONE");

    // hasUrl comes from the regex, not from accepted readable pages.
    let invalid_only = plan(q("https://localhost/1 https://a.local/2"));
    assert!(invalid_only.has_url);
    assert!(invalid_only.readable_page_urls.is_empty());

    // "https://" needs at least one trailing non-space character.
    assert!(!plan(q("see https://")).has_url);
    assert!(!plan(q("see http:// 后面")).has_url);
    assert!(plan(q("see HTTPS://A.EXAMPLE.COM/x")).has_url);
    assert_eq!(
        plan(q("see HTTPS://A.EXAMPLE.COM/x")).readable_page_urls,
        vec!["https://a.example.com/x"]
    );

    // A URL glued to CJK text keeps the trailing text inside the token; it is
    // not trailing punctuation, so it becomes part of the percent-encoded path.
    let glued = plan(q("看https://a.example.com/x，然后"));
    assert!(glued.has_url);
    assert_eq!(
        glued.readable_page_urls,
        vec!["https://a.example.com/x%EF%BC%8C%E7%84%B6%E5%90%8E"]
    );
}

#[test]
fn request_validation_and_defaults() {
    assert!(turn_tool_policy_plan("not json").is_none());
    assert!(turn_tool_policy_plan("[]").is_none());
    assert!(turn_tool_policy_plan(r#"{"apiStyle":"BOGUS"}"#).is_none());
    assert!(turn_tool_policy_plan(r#"{"apiStyle":"anthropic"}"#).is_none());
    assert!(turn_tool_policy_plan(r#"{}"#).is_none());

    // Minimal valid request: all omitted fields take the old Kotlin defaults
    // (provider fallback DEEPSEEK, AUTO style, allow tools, image allowed).
    let defaults = plan(json!({"apiStyle": "ANTHROPIC", "unknownField": true}));
    assert_eq!(defaults.base_url, "https://api.deepseek.com");
    assert_eq!(defaults.wire_model_id, "");
    assert!(defaults.official_deepseek);
    assert!(!defaults.official_flash);
    assert!(defaults.allow_client_session);
    assert_eq!(defaults.image_intent, "NONE");
    assert_eq!(defaults.search_route, "UNAVAILABLE");

    // Explicit false flags are honored.
    let flags = plan(json!({
        "apiStyle": "ANTHROPIC", "allowClientTools": false, "imageGenerationAllowed": false,
        "imageGenApi": {"enabled": true, "modelId": "img"}, "question": "帮我生成一张图片",
    }));
    assert!(!flags.allow_client_session);
    assert_eq!(flags.image_intent, "NONE");
    assert!(!flags.image_tool_enabled);
    assert!(flags.image_route_available);
}
