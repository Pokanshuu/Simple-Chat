use super::*;

fn open(query: &str, limit: i64) -> Session {
    Session::new(&json!({"query": query, "limit": limit}).to_string()).unwrap()
}

fn call(session: &mut Session, request: Value) -> Value {
    serde_json::from_str(&session.apply_json(&request.to_string()).unwrap()).unwrap()
}

#[test]
fn tokenizer_keeps_latin_words_and_chinese_bigrams_and_drops_stop_words() {
    let raw = plan(
        &json!({
            "op": "tokenize", "text": "我们之前聊过什么 hello world"
        })
        .to_string(),
    )
    .unwrap();
    let tokens: Vec<String> = serde_json::from_str::<Value>(&raw).unwrap()["tokens"]
        .as_array()
        .unwrap()
        .iter()
        .map(|token| token.as_str().unwrap().to_string())
        .collect();
    assert!(tokens.contains(&"聊过".to_string()));
    assert!(tokens.contains(&"hello".to_string()));
    assert!(!tokens.contains(&"我们".to_string()));
    assert!(!tokens.contains(&"什么".to_string()));

    let filtered = plan(
        &json!({
            "op": "tokenize", "text": "hello world", "filter": ["hello"]
        })
        .to_string(),
    )
    .unwrap();
    assert_eq!(
        serde_json::from_str::<Value>(&filtered).unwrap()["tokens"],
        json!(["hello"])
    );
}

#[test]
fn session_defers_short_queries_and_indexes_ranked_sessions() {
    let mut short = open("你好", 4);
    let plan = call(&mut short, json!({"op": "plan"}));
    assert_eq!(plan["early"], json!(true));
    assert_eq!(plan["result"]["reason"], json!("short-query"));

    let mut session = open("还记得我们聊过的 hello 吗", 4);
    let plan = call(&mut session, json!({"op": "plan"}));
    assert_eq!(plan["early"], json!(false));
    call(
        &mut session,
        json!({
            "op": "add",
            "id": "a",
            "title": "问候回应",
            "updatedAt": 1_700_000_000_000i64,
            "timeLabel": "2023/11/15 06:13",
            "messages": [
                {"role": "user", "content": "hello"},
                {"role": "assistant", "content": "你好！有什么可以帮你的吗？"}
            ]
        }),
    );
    let result = call(
        &mut session,
        json!({
            "op": "finish",
            "candidateCount": 1,
            "budgetHit": false,
            "nowMillis": 1_700_000_000_000i64
        }),
    );
    let text = result["text"].as_str().unwrap();
    assert!(text.contains("对话《问候回应》"));
    assert!(text.contains("hello"));
    assert_eq!(result["picked"], json!(1));
    assert_eq!(result["fallback"], json!(false));
    assert_eq!(result["reason"], json!("ok"));
}

#[test]
fn finish_falls_back_to_recent_sessions_only_with_recall_intent() {
    let mut session = open("我们之前聊过什么", 3);
    call(&mut session, json!({"op": "plan"}));
    for index in 1..=5 {
        call(
            &mut session,
            json!({
                "op": "add",
                "id": format!("s{index}"),
                "title": format!("会话{index}"),
                "updatedAt": 1_700_000_000_000i64 + index,
                "timeLabel": "t",
                "messages": [
                    {"role": "user", "content": "无关内容"},
                    {"role": "assistant", "content": "回答"}
                ]
            }),
        );
    }
    let result = call(
        &mut session,
        json!({
            "op": "finish", "candidateCount": 5, "budgetHit": false,
            "nowMillis": 1_700_000_000_000i64
        }),
    );
    assert_eq!(result["fallback"], json!(true));
    assert_eq!(result["picked"], json!(3));
    assert!(result["text"].as_str().unwrap().contains("会话5"));
}
