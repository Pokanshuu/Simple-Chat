use super::*;

fn runtime() -> ConversationRuntimeState {
    let mut runtime = ConversationRuntimeState::new();
    runtime
        .create_conversation("c1", "Chat", 1_000)
        .expect("create conversation");
    runtime
}

fn drain(runtime: &mut ConversationRuntimeState, cursor: &mut u64) -> Vec<RuntimeEvent> {
    let mut events = Vec::new();
    loop {
        let batch = runtime.poll_events(*cursor, 500);
        *cursor = batch.next_cursor;
        if batch.events.is_empty() {
            break;
        }
        events.extend(batch.events);
    }
    events
}

fn begin(runtime: &mut ConversationRuntimeState, turn_id: &str, message_id: &str, now: i64) -> TurnStarted {
    runtime
        .begin_turn(TurnRequest {
            turn_id: turn_id.into(),
            conversation_id: "c1".into(),
            message_id: message_id.into(),
            user_message: Some(NewMessage {
                id: format!("u-{message_id}"),
                content: "hello".into(),
                reasoning: String::new(),
            }),
            seed: None,
            now_millis: now,
        })
        .expect("begin turn")
}

fn text(value: &str) -> StreamDelta {
    StreamDelta::Text {
        text: value.into(),
    }
}

fn message_of(runtime: &ConversationRuntimeState, message_id: &str) -> RuntimeMessage {
    runtime
        .messages("c1", 0, 1000)
        .expect("messages")
        .messages
        .into_iter()
        .find(|message| message.id == message_id)
        .expect("message exists")
}

fn deltas(events: &[RuntimeEvent]) -> Vec<(String, u64, MessageDelta)> {
    events
        .iter()
        .filter_map(|event| match event {
            RuntimeEvent::MessageDelta {
                message_id,
                turn_id,
                seq,
                delta,
            } => {
                assert_eq!(turn_id, "t1");
                Some((message_id.clone(), *seq, delta.clone()))
            }
            _ => None,
        })
        .collect()
}

fn commits(events: &[RuntimeEvent]) -> Vec<(String, u64, RuntimeMessage)> {
    events
        .iter()
        .filter_map(|event| match event {
            RuntimeEvent::MessageCommitted {
                message_id,
                revision,
                snapshot,
            } => Some((
                message_id.clone(),
                *revision,
                snapshot.clone().expect("commit carries a snapshot"),
            )),
            _ => None,
        })
        .collect()
}

fn count_stream_events(
    runtime: &mut ConversationRuntimeState,
    cursor: &mut u64,
) -> (usize, usize, usize, usize) {
    let mut commits = 0usize;
    let mut deltas = 0usize;
    let mut bytes = 0usize;
    let mut max_len = 0usize;
    loop {
        let batch = runtime.poll_events(*cursor, 500);
        *cursor = batch.next_cursor;
        if batch.events.is_empty() {
            break;
        }
        for event in &batch.events {
            match event {
                RuntimeEvent::MessageCommitted { .. } => commits += 1,
                RuntimeEvent::MessageDelta {
                    delta: MessageDelta::Text { text },
                    ..
                } => {
                    deltas += 1;
                    bytes += text.len();
                    max_len = max_len.max(text.len());
                }
                RuntimeEvent::MessageDelta { .. } => deltas += 1,
                _ => {}
            }
        }
    }
    (commits, deltas, bytes, max_len)
}

#[test]
fn deltas_stream_and_full_commit_are_separate() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    let started = begin(&mut runtime, "t1", "a1", 1_000);
    assert_eq!(started.turn.phase, TurnPhase::Streaming);
    assert_eq!(started.turn.next_seq, 1);
    assert_eq!(started.message.status, MessageStatus::Streaming);

    let events = drain(&mut runtime, &mut cursor);
    let committed = commits(&events);
    assert_eq!(committed.len(), 2, "user message + empty assistant placeholder");
    assert_eq!(committed[0].0, "u-a1");
    assert_eq!(committed[0].2.status, MessageStatus::Done);
    assert_eq!(committed[1].0, "a1");
    assert_eq!(committed[1].2.status, MessageStatus::Streaming);
    assert!(committed[1].2.content.is_empty());
    assert!(events.iter().any(|event| matches!(
        event,
        RuntimeEvent::TurnChanged { turn: Some(turn) } if turn.turn_id == "t1"
    )));

    let ack = runtime
        .push_stream("t1", 1, 1_010, vec![text("Hel"), text("lo")])
        .expect("push batch 1");
    assert_eq!(ack.accepted, 2);
    assert_eq!(ack.next_seq, 3);
    assert!(!ack.ignored);
    assert_eq!(ack.message_id, "a1");
    assert_eq!(ack.revision, 1, "deltas do not bump the committed revision");

    let ack = runtime
        .push_stream(
            "t1",
            3,
            1_020,
            vec![
                StreamDelta::Reasoning {
                    text: "think".into(),
                },
                text("!"),
            ],
        )
        .expect("push batch 2");
    assert_eq!(ack.accepted, 2);
    assert_eq!(ack.next_seq, 5);

    let events = drain(&mut runtime, &mut cursor);
    assert!(
        !events
            .iter()
            .any(|event| matches!(event, RuntimeEvent::MessageCommitted { .. })),
        "no full message snapshot while streaming"
    );
    let delta_events = deltas(&events);
    assert_eq!(delta_events.len(), 4);
    assert_eq!(
        delta_events.iter().map(|(_, seq, _)| *seq).collect::<Vec<_>>(),
        vec![1, 2, 3, 4]
    );
    assert!(delta_events
        .iter()
        .all(|(message_id, _, _)| message_id == "a1"));
    assert_eq!(
        delta_events[0].2,
        MessageDelta::Text {
            text: "Hel".into()
        }
    );
    assert_eq!(
        delta_events[2].2,
        MessageDelta::Reasoning {
            text: "think".into()
        }
    );
    assert!(events.iter().any(
        |event| matches!(event, RuntimeEvent::SliceChanged { slice: StateSlice::Messages, .. })
    ));

    // Canonical state is visible through the window while streaming, but the
    // placeholder is still not committed (status Streaming, revision 1).
    let live = message_of(&runtime, "a1");
    assert_eq!(live.content, "Hello!");
    assert_eq!(live.reasoning, "think");
    assert_eq!(live.status, MessageStatus::Streaming);
    assert_eq!(live.revision, 1);

    let summary = runtime
        .finish_turn("t1", TurnOutcome::Completed, 1_030)
        .expect("finish turn");
    assert_eq!(summary.status, MessageStatus::Done);
    assert_eq!(summary.revision, 2);
    assert_eq!(summary.snapshot.content, "Hello!");
    assert_eq!(summary.snapshot.reasoning, "think");
    assert_eq!(summary.snapshot.updated_at, 1_030);

    let events = drain(&mut runtime, &mut cursor);
    let committed = commits(&events);
    assert_eq!(committed.len(), 1, "exactly one commit at finish");
    assert_eq!(committed[0].0, "a1");
    assert_eq!(committed[0].1, 2);
    assert_eq!(committed[0].2.content, "Hello!");
    assert_eq!(committed[0].2.status, MessageStatus::Done);
    assert!(events.iter().any(|event| matches!(
        event,
        RuntimeEvent::TurnChanged { turn: None }
    )));

    // Idempotent finish: same summary, no extra events.
    let again = runtime
        .finish_turn("t1", TurnOutcome::Completed, 9_999)
        .expect("second finish");
    assert_eq!(again, summary);
    assert!(drain(&mut runtime, &mut cursor).is_empty());

    let window = runtime.messages("c1", 0, 10).expect("window");
    assert_eq!(window.messages.len(), 2);
    assert_eq!(window.messages[1].content, "Hello!");
}

#[test]
fn sequence_is_strict_and_gaps_queue_resync() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    drain(&mut runtime, &mut cursor);

    assert_eq!(
        runtime
            .push_stream("t1", 0, 1_100, vec![text("x")])
            .expect_err("seq below expected"),
        RuntimeError::StaleSequence {
            expected: 1,
            actual: 0
        }
    );
    assert_eq!(
        runtime
            .push_stream("t1", 3, 1_100, vec![text("x")])
            .expect_err("seq gap"),
        RuntimeError::SequenceGap {
            expected: 1,
            actual: 3
        }
    );
    // A gap leaves canonical state untouched and queues Resync.
    assert_eq!(message_of(&runtime, "a1").content, "");
    let events = drain(&mut runtime, &mut cursor);
    assert!(matches!(
        events.as_slice(),
        [RuntimeEvent::Resync {
            slice: StateSlice::Messages,
            ..
        }]
    ));

    // The expected sequence still works after the rejected gap.
    let ack = runtime
        .push_stream("t1", 1, 1_100, vec![text("ok")])
        .expect("push expected seq");
    assert_eq!(ack.next_seq, 2);
    assert_eq!(message_of(&runtime, "a1").content, "ok");
    drain(&mut runtime, &mut cursor);

    // Replaying an already accepted batch is rejected.
    assert_eq!(
        runtime
            .push_stream("t1", 1, 1_100, vec![text("ok")])
            .expect_err("stale replay"),
        RuntimeError::StaleSequence {
            expected: 2,
            actual: 1
        }
    );
    assert_eq!(message_of(&runtime, "a1").content, "ok", "replay is ignored");

    // Empty batches are a no-op and do not consume a sequence number.
    let ack = runtime.push_stream("t1", 2, 1_100, vec![]).expect("empty batch");
    assert_eq!(ack.accepted, 0);
    assert_eq!(ack.next_seq, 2);
    assert_eq!(
        runtime
            .push_stream("t1", 2, 1_100, vec![text("!")])
            .expect("same seq after empty batch")
            .next_seq,
        3
    );

    // Unknown turn ids are not silently ignored.
    assert_eq!(
        runtime
            .push_stream("missing", 1, 1_100, vec![text("x")])
            .expect_err("unknown turn"),
        RuntimeError::NotFound {
            entity: "turn".into(),
            id: "missing".into()
        }
    );
}

#[test]
fn cancel_is_non_blocking_and_commits_partial_content() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    drain(&mut runtime, &mut cursor);
    runtime
        .push_stream("t1", 1, 1_010, vec![text("partial")])
        .expect("push");
    drain(&mut runtime, &mut cursor);

    runtime.cancel_turn("t1").expect("cancel");
    let events = drain(&mut runtime, &mut cursor);
    assert!(events.iter().any(|event| matches!(
        event,
        RuntimeEvent::TurnChanged {
            turn: Some(turn)
        } if turn.phase == TurnPhase::Cancelling && turn.turn_id == "t1"
    )));
    // No commit yet: cancel only flips the phase and returns.
    assert!(commits(&events).is_empty());
    assert_eq!(message_of(&runtime, "a1").content, "partial");

    // Late deltas are acknowledged as ignored and never applied.
    let ack = runtime
        .push_stream("t1", 2, 1_020, vec![text("late")])
        .expect("late push");
    assert!(ack.ignored);
    assert_eq!(ack.accepted, 0);
    assert_eq!(message_of(&runtime, "a1").content, "partial");
    assert!(drain(&mut runtime, &mut cursor).is_empty());

    // Cancel is idempotent.
    runtime.cancel_turn("t1").expect("cancel again");
    assert!(drain(&mut runtime, &mut cursor).is_empty());

    let summary = runtime
        .finish_turn("t1", TurnOutcome::Cancelled, 1_030)
        .expect("finish cancelled");
    assert_eq!(summary.status, MessageStatus::Stopped);
    assert_eq!(summary.snapshot.content, "partial");
    assert_eq!(summary.revision, 2);
    let events = drain(&mut runtime, &mut cursor);
    let committed = commits(&events);
    assert_eq!(committed.len(), 1);
    assert_eq!(committed[0].2.status, MessageStatus::Stopped);
    assert_eq!(committed[0].2.content, "partial");

    // Deltas arriving after finish are ignored, not applied.
    let ack = runtime
        .push_stream("t1", 3, 1_040, vec![text("later")])
        .expect("late push after finish");
    assert!(ack.ignored);
    assert_eq!(message_of(&runtime, "a1").content, "partial");

    // Finish is idempotent even with a different outcome/time.
    assert_eq!(
        runtime
            .finish_turn("t1", TurnOutcome::Completed, 1_050)
            .expect("finish again"),
        summary
    );
    // Cancelling a finished turn is a harmless no-op; unknown turns error.
    runtime.cancel_turn("t1").expect("cancel finished");
    assert!(matches!(
        runtime.cancel_turn("missing"),
        Err(RuntimeError::NotFound { .. })
    ));
}

#[test]
fn cancelled_turn_finished_as_completed_still_commits_stopped() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    drain(&mut runtime, &mut cursor);
    runtime
        .push_stream("t1", 1, 1_010, vec![text("half")])
        .expect("push");
    runtime.cancel_turn("t1").expect("cancel");
    let summary = runtime
        .finish_turn("t1", TurnOutcome::Completed, 1_020)
        .expect("finish");
    // The host asked to stop; a late normal end must not resurrect the turn.
    assert_eq!(summary.status, MessageStatus::Stopped);
    assert_eq!(summary.snapshot.content, "half");
}

#[test]
fn failed_turn_keeps_partial_content_and_records_error() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    drain(&mut runtime, &mut cursor);
    runtime
        .push_stream("t1", 1, 1_010, vec![text("partial")])
        .expect("push");
    drain(&mut runtime, &mut cursor);
    let summary = runtime
        .finish_turn(
            "t1",
            TurnOutcome::Failed {
                message: "network reset".into(),
            },
            1_020,
        )
        .expect("finish failed");
    assert_eq!(summary.status, MessageStatus::Error);
    assert_eq!(summary.snapshot.content, "partial");
    assert_eq!(
        summary.snapshot.error_message.as_deref(),
        Some("network reset")
    );
    assert_eq!(summary.revision, 2);
    let events = drain(&mut runtime, &mut cursor);
    let committed = commits(&events);
    assert_eq!(committed.len(), 1);
    assert_eq!(committed[0].2.status, MessageStatus::Error);
    assert_eq!(
        committed[0].2.error_message.as_deref(),
        Some("network reset")
    );
}

#[test]
fn block_channel_commits_timeline_thinking_and_usage() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    drain(&mut runtime, &mut cursor);
    let thinking_block = r#"{"type":"thinking","thinking":"","startedAt":1000}"#;
    let text_block = r#"{"type":"text","text":"","citations":[]}"#;
    let ack = runtime
        .push_stream(
            "t1",
            1,
            1_000,
            vec![
                StreamDelta::BlockStart {
                    index: 0,
                    block_json: thinking_block.into(),
                },
                StreamDelta::BlockThinking {
                    index: 0,
                    text: "plan".into(),
                },
                StreamDelta::Signature {
                    index: 0,
                    signature: "sig".into(),
                },
                StreamDelta::BlockStop { index: 0 },
            ],
        )
        .expect("thinking batch");
    assert_eq!(ack.next_seq, 5);
    let ack = runtime
        .push_stream(
            "t1",
            5,
            1_500,
            vec![
                StreamDelta::BlockStart {
                    index: 1,
                    block_json: text_block.into(),
                },
                StreamDelta::BlockText {
                    index: 1,
                    text: "answer".into(),
                },
                StreamDelta::Citation {
                    index: 1,
                    url: "https://e.example".into(),
                    title: Some("E".into()),
                    cited_text: "answer".into(),
                },
                StreamDelta::BlockStop { index: 1 },
                StreamDelta::Title {
                    text: "标题".into(),
                },
                StreamDelta::Stopped {
                    reason: Some("end_turn".into()),
                },
                StreamDelta::Usage {
                    prompt_tokens: 10,
                    completion_tokens: 5,
                    cache_hit_tokens: Some(2),
                },
            ],
        )
        .expect("text batch");
    assert_eq!(ack.next_seq, 12);

    let events = drain(&mut runtime, &mut cursor);
    let delta_events = deltas(&events);
    assert_eq!(delta_events.len(), 9, "usage/stopped produce no message delta");
    assert!(delta_events
        .iter()
        .all(|(_, seq, _)| *seq >= 1 && *seq <= 11));
    assert!(
        !events
            .iter()
            .any(|event| matches!(event, RuntimeEvent::MessageCommitted { .. })),
        "block deltas also stream without full snapshots"
    );
    let live = message_of(&runtime, "a1");
    assert_eq!(live.content, "answer");
    assert_eq!(live.reasoning, "plan");
    assert_eq!(live.title.as_deref(), Some("标题"));
    assert_eq!(live.stop_reason.as_deref(), Some("end_turn"));

    let summary = runtime
        .finish_turn("t1", TurnOutcome::Completed, 2_000)
        .expect("finish");
    assert_eq!(summary.status, MessageStatus::Done);
    assert_eq!(summary.snapshot.content, "answer");
    assert_eq!(summary.snapshot.reasoning, "plan");
    assert_eq!(
        summary.snapshot.usage,
        Some(TurnUsage {
            prompt_tokens: 10,
            completion_tokens: 5,
            cache_hit_tokens: Some(2)
        })
    );
    let timeline = summary
        .snapshot
        .timeline_json
        .as_deref()
        .expect("timeline JSON persisted");
    let blocks: Vec<Value> = serde_json::from_str(timeline).expect("timeline JSON array");
    assert_eq!(blocks.len(), 2);
    assert_eq!(blocks[0]["type"], "thinking");
    assert_eq!(blocks[0]["thinking"], "plan");
    assert_eq!(blocks[0]["signature"], "sig");
    assert_eq!(blocks[1]["type"], "text");
    assert_eq!(blocks[1]["text"], "answer");
    assert_eq!(blocks[1]["citations"][0]["url"], "https://e.example");

    let events = drain(&mut runtime, &mut cursor);
    let committed = commits(&events);
    assert_eq!(committed.len(), 1);
    assert_eq!(committed[0].2.timeline_json.as_deref(), Some(timeline));

    // A malformed block start is rejected without touching the state.
    let mut second = runtime;
    let error = second
        .begin_turn(TurnRequest {
            turn_id: "t2".into(),
            conversation_id: "c1".into(),
            message_id: "a2".into(),
            user_message: None,
            seed: None,
            now_millis: 3_000,
        })
        .expect("second turn");
    assert_eq!(second.turn.as_ref().unwrap().info.turn_id, "t2");
    assert_eq!(error.turn.next_seq, 1);
    drain(&mut second, &mut cursor);
    let bad = second
        .push_stream(
            "t2",
            1,
            3_000,
            vec![
                text("must-not-apply"),
                StreamDelta::BlockStart {
                    index: 0,
                    block_json: "not json".into(),
                },
            ],
        )
        .expect_err("malformed block");
    assert!(matches!(bad, RuntimeError::InvalidInput(_)));
    assert_eq!(message_of(&second, "a2").content, "");
    assert_eq!(second.turn.as_ref().unwrap().info.next_seq, 1);
}

#[test]
fn event_queue_overflow_emits_resync_and_keeps_latest_commit() {
    let mut runtime = ConversationRuntimeState::with_limits(8, 1_000_000);
    runtime.create_conversation("c1", "Chat", 1).expect("create");
    begin(&mut runtime, "t1", "a1", 1_000);
    assert!(runtime.pending_event_count() <= 8);
    // Do not drain: ten batches overflow the 8-event window.
    for index in 1..=10u64 {
        runtime
            .push_stream("t1", index, 1_500, vec![text(&index.to_string())])
            .expect("push");
    }
    assert!(runtime.pending_event_count() <= 8, "queue is bounded");
    let first = runtime.poll_events(0, 4);
    assert!(
        matches!(first.events.first(), Some(RuntimeEvent::Resync { slice: StateSlice::Messages, .. })),
        "a cursor that fell behind gets Resync first"
    );
    assert!(first.events.len() <= 4);

    let summary = runtime
        .finish_turn("t1", TurnOutcome::Completed, 2_000)
        .expect("finish");
    assert_eq!(summary.snapshot.content, "12345678910");
    // The newest commit survives even though the queue is full.
    let batch = runtime.poll_events(0, 8);
    assert!(matches!(
        batch.events.first(),
        Some(RuntimeEvent::Resync { .. })
    ));
    let committed = commits(&batch.events);
    assert!(
        committed
            .iter()
            .any(|(message_id, revision, snapshot)| message_id == "a1"
                && *revision == 2
                && snapshot.content == "12345678910"),
        "latest MessageCommitted must remain in the retained window"
    );

    // Canonical state is intact regardless of dropped events.
    let content = runtime
        .messages("c1", 0, 10)
        .expect("messages")
        .messages
        .last()
        .expect("assistant message")
        .content
        .clone();
    assert_eq!(content, "12345678910");

    // Draining after the resync cursor eventually catches up with no further gap.
    let mut cursor = batch.next_cursor;
    loop {
        let next = runtime.poll_events(cursor, 8);
        assert!(
            !next.events.iter().any(|event| matches!(event, RuntimeEvent::Resync { .. })),
            "cursor inside the retained window must not resync again"
        );
        if next.events.is_empty() {
            break;
        }
        cursor = next.next_cursor;
    }
}

#[test]
fn checkpoint_round_trip_restores_committed_and_streaming_state() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    runtime
        .push_stream("t1", 1, 1_010, vec![text("partial")])
        .expect("push");
    drain(&mut runtime, &mut cursor);

    let checkpoint = runtime.checkpoint("c1").expect("checkpoint");
    assert_eq!(checkpoint.messages.len(), 2);
    assert_eq!(checkpoint.messages[0].id, "u-a1");
    assert_eq!(checkpoint.messages[1].content, "partial");
    let turn = checkpoint.turn.as_ref().expect("turn checkpoint");
    assert_eq!(turn.phase, TurnPhase::Streaming);
    assert_eq!(turn.next_seq, 2);
    assert_eq!(turn.plain_answer, "partial");
    let cursor = checkpoint.cursor;

    let mut restored = ConversationRuntimeState::new();
    restored.load(checkpoint.clone()).expect("load");
    assert_eq!(restored.active_conversation().expect("active").id, "c1");
    let window = restored.messages("c1", 0, 10).expect("window");
    assert_eq!(window.messages.len(), 2);
    assert_eq!(window.messages[1].content, "partial");
    assert_eq!(window.messages[1].status, MessageStatus::Streaming);
    // The cursor resumes after the checkpoint: no replay of old events.
    assert!(restored.poll_events(cursor, 10).events.is_empty());

    // A restored in-flight turn is Cancelling: late deltas are ignored and
    // finish(Cancelled) commits the partial reply.
    let ack = restored
        .push_stream("t1", 2, 9, vec![text("late")])
        .expect("late push after load");
    assert!(ack.ignored);
    assert_eq!(
        restored.turn.as_ref().expect("restored turn").info.phase,
        TurnPhase::Cancelling
    );
    let summary = restored
        .finish_turn("t1", TurnOutcome::Cancelled, 2_000)
        .expect("finish restored turn");
    assert_eq!(summary.status, MessageStatus::Stopped);
    assert_eq!(summary.snapshot.content, "partial");
    // Replaying finish after reload is idempotent.
    assert_eq!(
        restored
            .finish_turn("t1", TurnOutcome::Cancelled, 3_000)
            .expect("finish again"),
        summary
    );

    // Committed checkpoint no longer carries a turn and restores cleanly.
    let done = restored.checkpoint("c1").expect("checkpoint done");
    assert!(done.turn.is_none());
    assert_eq!(done.messages[1].status, MessageStatus::Stopped);
    assert_eq!(done.messages[1].content, "partial");
    let mut third = ConversationRuntimeState::new();
    third.load(done).expect("load done");
    let window = third.messages("c1", 0, 10).expect("window");
    assert_eq!(window.messages[1].status, MessageStatus::Stopped);
    assert_eq!(window.messages[1].content, "partial");
    // A new turn can start after loading.
    let started = third
        .begin_turn(TurnRequest {
            turn_id: "t2".into(),
            conversation_id: "c1".into(),
            message_id: "a2".into(),
            user_message: Some(NewMessage {
                id: "u2".into(),
                content: "again".into(),
                reasoning: String::new(),
            }),
            seed: None,
            now_millis: 5_000,
        })
        .expect("begin after load");
    assert_eq!(started.turn.next_seq, 1);
    assert_eq!(
        third.messages("c1", 0, 10).expect("window").messages.len(),
        4
    );

    // Checkpoint validation failures are reported, not silently accepted.
    let mut bad = ConversationRuntimeState::new();
    let mut broken = checkpoint.clone();
    broken.messages[1].status = MessageStatus::Done;
    assert!(matches!(bad.load(broken), Err(RuntimeError::Checkpoint(_))));
    let mut duplicate = checkpoint.clone();
    duplicate.messages[0].id = duplicate.messages[1].id.clone();
    assert!(matches!(
        bad.load(duplicate),
        Err(RuntimeError::Checkpoint(_))
    ));
    let mut empty = checkpoint;
    empty.conversation_id = " ".into();
    assert!(matches!(bad.load(empty), Err(RuntimeError::Checkpoint(_))));
}

#[test]
fn checkpoint_restores_block_accumulator_for_cancelled_commit() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    drain(&mut runtime, &mut cursor);
    runtime
        .push_stream(
            "t1",
            1,
            1_000,
            vec![
                StreamDelta::BlockStart {
                    index: 0,
                    block_json: r#"{"type":"text","text":""}"#.into(),
                },
                StreamDelta::BlockText {
                    index: 0,
                    text: "block".into(),
                },
            ],
        )
        .expect("push block");
    let checkpoint = runtime.checkpoint("c1").expect("checkpoint");
    assert!(checkpoint.turn.as_ref().unwrap().accumulator_snapshot_json.is_some());
    let mut restored = ConversationRuntimeState::new();
    restored.load(checkpoint).expect("load");
    let ack = restored
        .push_stream("t1", 2, 1_000, vec![text("ignored")])
        .expect("ignored");
    assert!(ack.ignored);
    let summary = restored
        .finish_turn("t1", TurnOutcome::Cancelled, 2_000)
        .expect("finish");
    assert_eq!(summary.status, MessageStatus::Stopped);
    assert_eq!(summary.snapshot.content, "block");
    let timeline = summary.snapshot.timeline_json.expect("timeline restored");
    assert!(timeline.contains("\"block\""));
}

#[test]
fn poll_events_replay_is_idempotent_and_handles_future_cursors() {
    let mut runtime = runtime();
    begin(&mut runtime, "t1", "a1", 1_000);
    runtime
        .push_stream("t1", 1, 1_010, vec![text("a")])
        .expect("push");

    let first = runtime.poll_events(0, 5);
    assert_eq!(first.events.len(), 5);
    let again = runtime.poll_events(0, 5);
    assert_eq!(first, again, "same cursor replays the same batch");
    let rest = runtime.poll_events(first.next_cursor, 100);
    assert!(!rest.events.is_empty());
    let after = runtime.poll_events(rest.next_cursor, 100);
    assert!(after.events.is_empty());
    assert_eq!(after.next_cursor, rest.next_cursor);

    // A cursor ahead of this runtime (for example after a runtime restart) is
    // treated as a broken cursor and answered with Resync + the latest cursor.
    let future = runtime.poll_events(rest.next_cursor + 50, 10);
    assert!(matches!(
        future.events.as_slice(),
        [RuntimeEvent::Resync {
            slice: StateSlice::Messages,
            ..
        }]
    ));
    assert_eq!(future.next_cursor, rest.next_cursor);

    // `max == 0` returns nothing and does not move the cursor.
    let none = runtime.poll_events(0, 0);
    assert!(none.events.is_empty());
    assert_eq!(none.next_cursor, 0);
}

#[test]
fn large_reply_streams_only_deltas_with_bounded_snapshots() {
    let mut runtime = ConversationRuntimeState::with_limits(10_000, 100_000_000);
    runtime.create_conversation("c1", "Chat", 1).expect("create");
    begin(&mut runtime, "t1", "a1", 1_000);

    let mut cursor = 0u64;
    let (mut commits_seen, mut deltas_seen, mut delta_bytes, mut max_delta_len) =
        count_stream_events(&mut runtime, &mut cursor);
    assert_eq!(
        commits_seen, 2,
        "only the user message + empty placeholder at begin"
    );
    assert_eq!(deltas_seen, 0);

    let body: String = (0..4000)
        .map(|index| char::from(b'a' + (index % 26) as u8))
        .collect();
    let bytes = body.as_bytes();
    let mut next_seq = 1u64;
    let mut batch_count = 0usize;
    for chunk in bytes.chunks(10) {
        let text = std::str::from_utf8(chunk).expect("ASCII chunk").to_string();
        let ack = runtime
            .push_stream("t1", next_seq, 1_500, vec![text_ref(&text)])
            .expect("push chunk");
        next_seq = ack.next_seq;
        batch_count += 1;
        let (commits, deltas, payload, max_len) = count_stream_events(&mut runtime, &mut cursor);
        commits_seen += commits;
        deltas_seen += deltas;
        delta_bytes += payload;
        max_delta_len = max_delta_len.max(max_len);
    }
    assert_eq!(batch_count, 400);
    assert_eq!(commits_seen, 2, "no full snapshot while streaming");
    assert_eq!(deltas_seen, 400);
    assert_eq!(delta_bytes, 4000, "delta payload is ~content bytes");
    assert_eq!(max_delta_len, 10, "each delta carries only the chunk");
    assert_eq!(message_of(&runtime, "a1").content, body);

    let summary = runtime
        .finish_turn("t1", TurnOutcome::Completed, 2_000)
        .expect("finish");
    assert_eq!(summary.snapshot.content.len(), 4000);
    let (commits, deltas, _, _) = count_stream_events(&mut runtime, &mut cursor);
    commits_seen += commits;
    deltas_seen += deltas;
    assert_eq!(
        commits_seen, 3,
        "user + placeholder + final commit; zero snapshots while streaming"
    );
    assert_eq!(deltas_seen, 400, "no extra delta at finish");
}

fn text_ref(value: &str) -> StreamDelta {
    StreamDelta::Text {
        text: value.to_string(),
    }
}

#[test]
fn conversations_messages_and_windows_are_consistent() {
    let mut runtime = ConversationRuntimeState::new();
    let mut cursor = 0u64;
    let first = runtime.create_conversation("c1", "One", 1).expect("c1");
    assert!(first.active);
    let second = runtime.create_conversation("c2", "Two", 2).expect("c2");
    assert!(!second.active);
    assert_eq!(runtime.active_conversation().expect("active").id, "c1");
    runtime.open_conversation("c2").expect("open c2");
    assert_eq!(runtime.active_conversation().expect("active").id, "c2");
    assert!(matches!(
        runtime.open_conversation("missing"),
        Err(RuntimeError::NotFound { .. })
    ));
    assert!(matches!(
        runtime.create_conversation("c1", "dup", 3),
        Err(RuntimeError::InvalidState(_))
    ));
    runtime.open_conversation("c1").expect("open c1");

    let user = runtime
        .append_message("c1", "m1", MessageRole::User, "hi", "", 10)
        .expect("m1");
    assert_eq!(user.revision, 1);
    runtime
        .append_message("c1", "m2", MessageRole::Assistant, "yo", "r", 11)
        .expect("m2");
    assert!(matches!(
        runtime.append_message("c1", "m1", MessageRole::User, "dup", "", 12),
        Err(RuntimeError::InvalidInput(_))
    ));
    assert!(matches!(
        runtime.append_message("missing", "m3", MessageRole::User, "x", "", 12),
        Err(RuntimeError::NotFound { .. })
    ));

    let all = runtime.messages("c1", 0, 100).expect("all");
    assert_eq!(all.total, 2);
    assert_eq!(all.messages.len(), 2);
    let page = runtime.messages("c1", 1, 1).expect("page");
    assert_eq!(page.messages.len(), 1);
    assert_eq!(page.messages[0].id, "m2");
    let empty = runtime.messages("c1", 5, 10).expect("empty page");
    assert!(empty.messages.is_empty());
    assert_eq!(empty.total, 2);
    assert!(matches!(
        runtime.messages("missing", 0, 10),
        Err(RuntimeError::NotFound { .. })
    ));

    let events = drain(&mut runtime, &mut cursor);
    assert_eq!(commits(&events).len(), 2);

    // Appending during an active turn is refused; switching conversations too.
    begin(&mut runtime, "t1", "a1", 1_000);
    assert!(matches!(
        runtime.append_message("c1", "m3", MessageRole::User, "x", "", 1_001),
        Err(RuntimeError::InvalidState(_))
    ));
    assert!(matches!(
        runtime.open_conversation("c2"),
        Err(RuntimeError::InvalidState(_))
    ));
    // Beginning a second turn while one is active is refused.
    assert!(matches!(
        runtime.begin_turn(TurnRequest {
            turn_id: "t2".into(),
            conversation_id: "c1".into(),
            message_id: "a2".into(),
            user_message: None,
            seed: None,
            now_millis: 1_002,
        }),
        Err(RuntimeError::InvalidState(_))
    ));

    // An empty conversation id is an input error, not a panic.
    let mut empty_runtime = ConversationRuntimeState::new();
    assert!(matches!(
        empty_runtime.create_conversation(" ", "x", 1),
        Err(RuntimeError::InvalidInput(_))
    ));
    assert!(matches!(
        empty_runtime.checkpoint("c1"),
        Err(RuntimeError::NotFound { .. })
    ));
}

#[test]
fn rejected_begin_turn_does_not_append_the_user_message() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    runtime
        .append_message("c1", "existing", MessageRole::User, "x", "", 10)
        .expect("seed message");
    drain(&mut runtime, &mut cursor);

    let error = runtime
        .begin_turn(TurnRequest {
            turn_id: "t1".into(),
            conversation_id: "c1".into(),
            message_id: "existing".into(),
            user_message: Some(NewMessage {
                id: "new-user".into(),
                content: "y".into(),
                reasoning: String::new(),
            }),
            seed: None,
            now_millis: 20,
        })
        .expect_err("duplicate assistant placeholder id");
    assert!(matches!(error, RuntimeError::InvalidInput(_)));
    // Nothing was appended and no event was queued.
    let window = runtime.messages("c1", 0, 10).expect("window");
    assert_eq!(window.messages.len(), 1);
    assert_eq!(window.messages[0].id, "existing");
    assert!(runtime.turn.is_none());
    assert!(runtime.poll_events(cursor, 10).events.is_empty());

    // Duplicate user message ids are also rejected atomically.
    let error = runtime
        .begin_turn(TurnRequest {
            turn_id: "t2".into(),
            conversation_id: "c1".into(),
            message_id: "a2".into(),
            user_message: Some(NewMessage {
                id: "existing".into(),
                content: "again".into(),
                reasoning: String::new(),
            }),
            seed: None,
            now_millis: 30,
        })
        .expect_err("duplicate user message id");
    assert!(matches!(error, RuntimeError::InvalidInput(_)));
    assert_eq!(runtime.messages("c1", 0, 10).expect("window").messages.len(), 1);
    assert!(runtime.turn.is_none());

    // The same ids work once they are unique.
    let started = runtime
        .begin_turn(TurnRequest {
            turn_id: "t3".into(),
            conversation_id: "c1".into(),
            message_id: "a2".into(),
            user_message: Some(NewMessage {
                id: "u2".into(),
                content: "y".into(),
                reasoning: String::new(),
            }),
            seed: None,
            now_millis: 40,
        })
        .expect("valid begin");
    assert_eq!(started.turn.turn_id, "t3");
    assert_eq!(runtime.messages("c1", 0, 10).expect("window").messages.len(), 3);
}

#[test]
fn seeded_continuation_resumes_blocks_and_reset_restores_seed() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    drain(&mut runtime, &mut cursor);
    runtime
        .push_stream(
            "t1",
            1,
            1_000,
            vec![
                StreamDelta::BlockStart {
                    index: 0,
                    block_json: r#"{"type":"thinking","thinking":"","startedAt":1000}"#.into(),
                },
                StreamDelta::BlockThinking {
                    index: 0,
                    text: "think".into(),
                },
                StreamDelta::BlockStop { index: 0 },
                StreamDelta::BlockStart {
                    index: 1,
                    block_json: r#"{"type":"text","text":"","citations":[]}"#.into(),
                },
                StreamDelta::BlockText {
                    index: 1,
                    text: "first".into(),
                },
                StreamDelta::BlockStop { index: 1 },
            ],
        )
        .expect("first turn blocks");
    let first = runtime
        .finish_turn("t1", TurnOutcome::Completed, 2_000)
        .expect("finish first");
    assert_eq!(first.snapshot.content, "first");
    assert_eq!(first.snapshot.reasoning, "think");
    drain(&mut runtime, &mut cursor);

    let seed = TurnSeed {
        content: first.snapshot.content.clone(),
        reasoning: first.snapshot.reasoning.clone(),
        timeline_json: first.snapshot.timeline_json.clone(),
    };
    let started = runtime
        .begin_turn(TurnRequest {
            turn_id: "t2".into(),
            conversation_id: "c1".into(),
            message_id: "a1".into(),
            user_message: None,
            seed: Some(seed),
            now_millis: 3_000,
        })
        .expect("seeded begin");
    assert_eq!(started.turn.next_seq, 1);
    assert_eq!(started.message.id, "a1");
    assert_eq!(started.message.content, "first");
    assert_eq!(started.message.reasoning, "think");
    assert_eq!(
        runtime.messages("c1", 0, 10).expect("window").messages.len(),
        2,
        "continuation reuses the existing assistant row"
    );
    let events = drain(&mut runtime, &mut cursor);
    assert!(commits(&events).iter().any(|(id, _, snapshot)| {
        id == "a1" && snapshot.status == MessageStatus::Streaming && snapshot.content == "first"
    }));

    // New response blocks restart their response-scoped indices at 0 and are
    // appended after the seeded blocks.
    runtime
        .push_stream(
            "t2",
            1,
            3_100,
            vec![
                StreamDelta::BlockStart {
                    index: 0,
                    block_json: r#"{"type":"thinking","thinking":"","startedAt":3100}"#.into(),
                },
                StreamDelta::BlockThinking {
                    index: 0,
                    text: "more".into(),
                },
                StreamDelta::BlockStop { index: 0 },
                StreamDelta::BlockStart {
                    index: 1,
                    block_json: r#"{"type":"text","text":"","citations":[]}"#.into(),
                },
                StreamDelta::BlockText {
                    index: 1,
                    text: " continued".into(),
                },
                StreamDelta::BlockStop { index: 1 },
            ],
        )
        .expect("continuation blocks");
    let live = message_of(&runtime, "a1");
    assert_eq!(live.content, "first continued");
    assert_eq!(live.reasoning, "thinkmore");

    // Reset rewinds to the seeded baseline; deltas from the discarded attempt
    // are gone and the sequence restarts at 1.
    let reset = runtime.reset_turn("t2", 4_000).expect("reset");
    assert_eq!(reset.turn.next_seq, 1);
    assert_eq!(reset.message.content, "first");
    assert_eq!(reset.message.reasoning, "think");
    assert_eq!(message_of(&runtime, "a1").content, "first");
    let events = drain(&mut runtime, &mut cursor);
    assert!(commits(&events)
        .iter()
        .any(|(id, _, snapshot)| id == "a1" && snapshot.content == "first"));
    assert!(matches!(
        runtime.push_stream("t2", 0, 4_100, vec![text("x")]),
        Err(RuntimeError::StaleSequence {
            expected: 1,
            actual: 0
        })
    ));
    runtime
        .push_stream(
            "t2",
            1,
            4_100,
            vec![
                StreamDelta::BlockStart {
                    index: 0,
                    block_json: r#"{"type":"text","text":"","citations":[]}"#.into(),
                },
                StreamDelta::BlockText {
                    index: 0,
                    text: "!".into(),
                },
                StreamDelta::BlockStop { index: 0 },
            ],
        )
        .expect("push after reset");
    let summary = runtime
        .finish_turn("t2", TurnOutcome::Completed, 5_000)
        .expect("finish continuation");
    assert_eq!(summary.status, MessageStatus::Done);
    assert_eq!(summary.snapshot.content, "first!");
    assert_eq!(summary.snapshot.reasoning, "think");
    let blocks: Vec<Value> =
        serde_json::from_str(summary.snapshot.timeline_json.as_deref().expect("timeline"))
            .expect("timeline array");
    assert_eq!(
        blocks.len(),
        3,
        "reset restores the seeded thinking/text blocks, then the new text block"
    );
    assert_eq!(blocks[0]["thinking"], "think");
    assert_eq!(blocks[1]["text"], "first");
    assert_eq!(blocks[2]["text"], "!");
}

#[test]
fn reset_turn_rewinds_plain_channel_and_restarts_sequence() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    drain(&mut runtime, &mut cursor);
    runtime
        .push_stream(
            "t1",
            1,
            1_010,
            vec![
                text("draft"),
                StreamDelta::Reasoning {
                    text: "old".into(),
                },
            ],
        )
        .expect("push draft");
    runtime
        .push_stream("t1", 3, 1_020, vec![text(" more")])
        .expect("push more");
    assert_eq!(message_of(&runtime, "a1").content, "draft more");

    let reset = runtime.reset_turn("t1", 2_000).expect("reset plain turn");
    assert_eq!(reset.turn.next_seq, 1);
    let live = message_of(&runtime, "a1");
    assert_eq!(live.content, "");
    assert_eq!(live.reasoning, "");
    assert_eq!(live.status, MessageStatus::Streaming);
    let events = drain(&mut runtime, &mut cursor);
    assert!(commits(&events)
        .iter()
        .any(|(id, _, snapshot)| id == "a1" && snapshot.content.is_empty()));
    assert!(matches!(
        runtime.push_stream("t1", 0, 2_100, vec![text("x")]),
        Err(RuntimeError::StaleSequence {
            expected: 1,
            actual: 0
        })
    ));
    runtime
        .push_stream("t1", 1, 2_100, vec![text("final")])
        .expect("push final");
    let summary = runtime
        .finish_turn("t1", TurnOutcome::Completed, 3_000)
        .expect("finish");
    assert_eq!(summary.snapshot.content, "final");
    assert!(summary.snapshot.timeline_json.is_none());

    assert!(matches!(
        runtime.reset_turn("missing", 3_100),
        Err(RuntimeError::NotFound { .. })
    ));
    begin(&mut runtime, "t9", "a9", 4_000);
    drain(&mut runtime, &mut cursor);
    runtime.cancel_turn("t9").expect("cancel");
    assert!(matches!(
        runtime.reset_turn("t9", 4_100),
        Err(RuntimeError::InvalidState(_))
    ));
}

#[test]
fn append_turn_blocks_merges_evidence_and_survives_commit() {
    let mut runtime = runtime();
    let mut cursor = 0u64;
    begin(&mut runtime, "t1", "a1", 1_000);
    drain(&mut runtime, &mut cursor);
    runtime
        .push_stream(
            "t1",
            1,
            1_000,
            vec![
                StreamDelta::BlockStart {
                    index: 0,
                    block_json: r#"{"type":"text","text":"","citations":[]}"#.into(),
                },
                StreamDelta::BlockText {
                    index: 0,
                    text: "answer".into(),
                },
                StreamDelta::BlockStop { index: 0 },
            ],
        )
        .expect("answer block");
    let evidence = r#"[{"type":"tool_use","id":"search-1","name":"simplechat_independent_search","kind":"independent_web_search","action":"search","queries":["q"]},{"type":"search_result","toolUseId":"search-1","kind":"independent_web_search","results":[{"url":"https://e.example","title":"E"}]}]"#;
    runtime
        .append_turn_blocks("t1", evidence, 1_500)
        .expect("append evidence");
    assert_eq!(message_of(&runtime, "a1").content, "answer");
    assert!(matches!(
        runtime.append_turn_blocks("t1", r#"{"not":"an array"}"#, 1_550),
        Err(RuntimeError::InvalidInput(_))
    ));
    // A later block delta still lands after the appended evidence.
    runtime
            .push_stream(
                "t1",
                4,
                1_600,
            vec![
                StreamDelta::BlockStart {
                    index: 3,
                    block_json: r#"{"type":"text","text":"","citations":[]}"#.into(),
                },
                StreamDelta::BlockText {
                    index: 3,
                    text: " done".into(),
                },
                StreamDelta::BlockStop { index: 3 },
            ],
        )
        .expect("text after evidence");
    assert_eq!(message_of(&runtime, "a1").content, "answer done");
    let summary = runtime
        .finish_turn("t1", TurnOutcome::Completed, 2_000)
        .expect("finish");
    let blocks: Vec<Value> =
        serde_json::from_str(summary.snapshot.timeline_json.as_deref().expect("timeline"))
            .expect("timeline array");
    assert_eq!(blocks.len(), 4);
    assert_eq!(blocks[0]["type"], "text");
    assert_eq!(blocks[1]["type"], "tool_use");
    assert_eq!(blocks[2]["type"], "search_result");
    assert_eq!(blocks[3]["text"], " done");
    // Late evidence after finish is ignored (no error, no state change).
    runtime
        .append_turn_blocks("t1", evidence, 9_000)
        .expect("late append ignored");
    assert!(matches!(
        runtime.append_turn_blocks("t1", "not json", 9_000),
        Err(RuntimeError::InvalidInput(_))
    ));
    assert!(matches!(
        runtime.append_turn_blocks("missing", "[]", 9_000),
        Err(RuntimeError::NotFound { .. })
    ));
}
