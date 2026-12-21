use super::*;
use message_tree::*;

fn light(id: &str, parent_id: &str, role: Role, variant_index: i32, active: bool) -> MessageLight {
    MessageLight {
        id: id.to_string(),
        parent_id: parent_id.to_string(),
        role,
        active,
        visible: true,
        trashed_at: None,
        variant_index,
        version_group: None,
    }
}

fn hidden(mut message: MessageLight) -> MessageLight {
    message.visible = false;
    message.trashed_at = Some(1);
    message
}

fn ids_set(ids: &[&str]) -> HashSet<String> {
    ids.iter().map(|id| (*id).to_string()).collect()
}

fn path_ids(path: &[MessageLight]) -> Vec<&str> {
    path.iter().map(|m| m.id.as_str()).collect()
}

#[test]
fn root_parent_is_the_original_empty_string() {
    assert_eq!(ROOT_PARENT, "");
    let tree = vec![light("u1", ROOT_PARENT, Role::User, 0, true)];
    assert_eq!(path_ids(&active_path(&tree)), vec!["u1"]);
    // The legacy sentinel must no longer count as the root.
    let legacy = vec![light("u1", "__root__", Role::User, 0, true)];
    assert!(active_path(&legacy).is_empty());
}

#[test]
fn token_estimate_matches_kotlin_unicode_utf16_weighting() {
    assert_eq!(estimate_tokens(""), 0);
    assert_eq!(estimate_tokens("a"), 1);
    assert_eq!(estimate_tokens("的"), 1);
    assert_eq!(estimate_tokens("abcd"), 1); // 12 / 12
    assert_eq!(estimate_tokens("abcdef"), 2); // 18 / 12 = 1.5 -> 2
    assert_eq!(estimate_tokens("abcdefghij"), 3); // 30 / 12 = 2.5 -> 3
    assert_eq!(estimate_tokens("你好世界"), 3); // 32 / 12 = 2.67 -> 3
    assert_eq!(estimate_tokens("这是一段中文文本内容"), 7); // 80 / 12 = 6.67 -> 7
    assert_eq!(estimate_tokens("a你好"), 2); // 19 / 12 = 1.58 -> 2

    // Emoji and CJK extension characters are surrogate pairs in UTF-16:
    // Kotlin strings see two non-CJK code units, not one scalar.
    assert_eq!(estimate_tokens("😀"), 1); // 6 / 12 = 0.5 -> 1
    assert_eq!(estimate_tokens("😀😀😀😀"), 2); // 8 units: 24 / 12 = 2
    assert_eq!(estimate_tokens("𠀀"), 1); // U+20000: two surrogate units
    assert_eq!(estimate_tokens("𠀀𠀀𠀀𠀀"), 2); // 8 units: 24 / 12 = 2
}

#[test]
fn aggregate_token_estimate_rounds_once_after_summing_weights() {
    assert_eq!(estimate_tokens_all(std::iter::empty::<&str>()), 0);
    assert_eq!(estimate_tokens_all(["", ""]), 0);

    // Per-segment rounding would produce 8 and 6 respectively; Kotlin sums
    // twelfths first and rounds once.
    assert_eq!(estimate_tokens_all(["a"; 8]), 2); // 8 * 3 = 24 -> 2
    assert_eq!(estimate_tokens_all(["a"; 6]), 2); // 6 * 3 = 18 -> 1.5 -> 2
    assert_eq!(estimate_tokens_all(["你", "好"]), 1); // 8 + 8 = 16 -> 1
    assert_eq!(estimate_tokens_all(["😀"; 4]), 2); // 4 * 6 = 24 -> 2
    assert_eq!(estimate_tokens_all(["你好世界", "abcd"]), 4); // 32 + 12 = 44 -> 3.67 -> 4
}

#[test]
fn ancestry_walks_root_to_target_including_inactive_nodes() {
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        light("a1", "u1", Role::Assistant, 0, false),
        light("u2", "a1", Role::User, 0, true),
        light("a2", "u2", Role::Assistant, 0, true),
        light("old", "u1", Role::Assistant, 1, false),
    ];
    assert_eq!(path_ids(&ancestry(&tree, "u2")), vec!["u1", "a1", "u2"]);
    assert_eq!(
        path_ids(&ancestry(&tree, "a2")),
        vec!["u1", "a1", "u2", "a2"]
    );
    assert!(ancestry(&tree, "missing").is_empty());
    assert!(ancestry(&tree, ROOT_PARENT).is_empty());
}

#[test]
fn ancestry_rejects_broken_chains_and_cycles() {
    let missing_parent = vec![light("a", "missing", Role::User, 0, true)];
    assert!(ancestry(&missing_parent, "a").is_empty());

    let cyclic = vec![
        light("a", "b", Role::User, 0, true),
        light("b", "a", Role::Assistant, 0, true),
    ];
    assert!(ancestry(&cyclic, "a").is_empty());
}

#[test]
fn active_path_follows_active_children_and_ignores_inactive_siblings() {
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        light("a1", "u1", Role::Assistant, 0, false),
        light("a2", "u1", Role::Assistant, 1, true),
        light("u2", "a2", Role::User, 0, true),
    ];
    assert_eq!(path_ids(&active_path(&tree)), vec!["u1", "a2", "u2"]);
}

#[test]
fn active_path_selection_is_deterministic_by_variant_then_id() {
    // Two active siblings with the same variant index: the smaller id wins,
    // regardless of slice order.
    let tree = vec![
        light("z", ROOT_PARENT, Role::User, 0, true),
        light("m", ROOT_PARENT, Role::User, 0, false),
        light("a", ROOT_PARENT, Role::User, 0, true),
        light("b2", "a", Role::Assistant, 1, true),
        light("a2", "a", Role::Assistant, 1, true),
    ];
    assert_eq!(path_ids(&active_path(&tree)), vec!["a", "a2"]);

    let by_variant = vec![
        light("second", ROOT_PARENT, Role::User, 2, true),
        light("first", ROOT_PARENT, Role::User, 1, true),
    ];
    assert_eq!(path_ids(&active_path(&by_variant)), vec!["first"]);
}

#[test]
fn active_path_stops_on_a_cycle_instead_of_looping() {
    let cyclic = vec![
        light("r", ROOT_PARENT, Role::User, 0, true),
        light("a", "r", Role::Assistant, 0, true),
        light("b", "a", Role::User, 0, true),
        light("a", "b", Role::Assistant, 0, true),
    ];
    let path = active_path(&cyclic);
    assert_eq!(path_ids(&path), vec!["r", "a", "b"]);
}

#[test]
fn projection_keeps_hidden_bridge_in_the_middle_but_trims_hidden_tail() {
    let bridge = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        hidden(light("a1", "u1", Role::Assistant, 0, true)),
        light("u2", "a1", Role::User, 0, true),
    ];
    assert_eq!(
        path_ids(&active_path_for_projection(&bridge)),
        vec!["u1", "a1", "u2"]
    );

    let tail = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        hidden(light("a1", "u1", Role::Assistant, 0, true)),
    ];
    assert_eq!(path_ids(&active_path_for_projection(&tail)), vec!["u1"]);

    // A whole hidden chain with no visible descendant is also trimmed.
    let hidden_chain_tail = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        hidden(light("a1", "u1", Role::Assistant, 0, true)),
        hidden(light("u2", "a1", Role::User, 0, true)),
    ];
    assert_eq!(
        path_ids(&active_path_for_projection(&hidden_chain_tail)),
        vec!["u1"]
    );
}

#[test]
fn projection_keeps_a_hidden_bridge_leading_through_hidden_nodes_to_visible() {
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        hidden(light("h1", "u1", Role::Assistant, 0, true)),
        hidden(light("h2", "h1", Role::User, 0, true)),
        light("a1", "h2", Role::Assistant, 0, true),
    ];
    assert_eq!(
        path_ids(&active_path_for_projection(&tree)),
        vec!["u1", "h1", "h2", "a1"]
    );
}

#[test]
fn projection_falls_back_to_smallest_visible_sibling_deterministically() {
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        hidden(light("a1", "u1", Role::Assistant, 1, true)),
        light("a1c", "u1", Role::Assistant, 2, false),
        light("a1b", "u1", Role::Assistant, 2, false),
        light("a0", "u1", Role::Assistant, 3, false),
    ];
    assert_eq!(
        path_ids(&active_path_for_projection(&tree)),
        vec!["u1", "a1b"]
    );
}

#[test]
fn version_ids_groups_same_parent_and_role_even_with_blank_version_group() {
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        light("a1", "u1", Role::Assistant, 0, false),
        light("a2", "u1", Role::Assistant, 1, true),
        light("a3", "u1", Role::Assistant, 2, false),
    ];
    let mut a1 = tree[1].clone();
    a1.version_group = Some(String::new());
    assert_eq!(version_ids(&tree, &a1), ids_set(&["a1", "a2", "a3"]));
}

#[test]
fn version_ids_uses_nonempty_version_group_across_parents_but_not_blank() {
    let mut a1 = light("a1", "u1", Role::Assistant, 0, true);
    a1.version_group = Some("g1".to_string());
    let mut a2 = light("a2", "u0", Role::Assistant, 1, false);
    a2.version_group = Some("g1".to_string());
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        a1.clone(),
        a2,
    ];
    assert_eq!(version_ids(&tree, &a1), ids_set(&["a1", "a2"]));

    let mut blank1 = light("b1", "u1", Role::Assistant, 0, true);
    blank1.version_group = Some(String::new());
    let mut blank2 = light("b2", "u0", Role::Assistant, 1, false);
    blank2.version_group = Some(String::new());
    let blank_tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        blank1.clone(),
        blank2,
    ];
    assert_eq!(version_ids(&blank_tree, &blank1), ids_set(&["b1"]));
}

#[test]
fn version_ids_requires_matching_role() {
    let mut question = light("q1", "a0", Role::User, 0, true);
    question.version_group = Some("a0".to_string());
    let mut reply = light("a1", "a0", Role::Assistant, 1, false);
    reply.version_group = Some("a0".to_string());
    let mut question2 = light("q2", "a0", Role::User, 2, false);
    question2.version_group = Some("a0".to_string());
    let tree = vec![
        light("a0", ROOT_PARENT, Role::Assistant, 0, true),
        question.clone(),
        reply,
        question2,
    ];
    assert_eq!(version_ids(&tree, &question), ids_set(&["q1", "q2"]));
}

#[test]
fn deletion_scope_current_keep_branches_only_removes_selected_ids() {
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        light("a1", "u1", Role::Assistant, 0, true),
        light("a1b", "u1", Role::Assistant, 1, false),
        light("u2", "a1", Role::User, 0, true),
    ];
    let selected = ids_set(&["a1"]);
    assert_eq!(
        deletion_ids(&tree, &selected, MessageDeletionScope::CurrentKeepBranches),
        ids_set(&["a1"])
    );
    let selected_both = ids_set(&["a1", "u2"]);
    assert_eq!(
        deletion_ids(
            &tree,
            &selected_both,
            MessageDeletionScope::CurrentKeepBranches
        ),
        ids_set(&["a1", "u2"])
    );
}

#[test]
fn deletion_scope_all_versions_removes_version_group_without_descendants() {
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        light("a1", "u1", Role::Assistant, 0, true),
        light("a1b", "u1", Role::Assistant, 1, false),
        light("u2", "a1", Role::User, 0, true),
        light("a2", "u2", Role::Assistant, 0, true),
    ];
    assert_eq!(
        deletion_ids(&tree, &ids_set(&["a1"]), MessageDeletionScope::AllVersions),
        ids_set(&["a1", "a1b"])
    );
    assert_eq!(
        deletion_ids(
            &tree,
            &ids_set(&["a1", "u2"]),
            MessageDeletionScope::AllVersions
        ),
        ids_set(&["a1", "a1b", "u2"])
    );
}

#[test]
fn deletion_scope_current_and_descendants_removes_all_branch_children() {
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        light("a1", "u1", Role::Assistant, 0, true),
        light("a1b", "u1", Role::Assistant, 1, false),
        light("u2", "a1", Role::User, 0, true),
        light("u2b", "a1b", Role::User, 0, true),
        light("a2", "u2", Role::Assistant, 0, true),
        light("a2b", "u2", Role::Assistant, 1, false),
        light("a2c", "u2b", Role::Assistant, 0, true),
        light("u3", "a2", Role::User, 0, true),
        light("u3b", "a2b", Role::User, 0, true),
    ];
    assert_eq!(
        deletion_ids(
            &tree,
            &ids_set(&["a1"]),
            MessageDeletionScope::CurrentAndDescendants
        ),
        ids_set(&["a1", "u2", "a2", "a2b", "u3", "u3b"])
    );
    assert_eq!(
        descendant_ids(&tree, &ids_set(&["a1b"])),
        ids_set(&["a1b", "u2b", "a2c"])
    );
    assert_eq!(
        deletion_ids(
            &tree,
            &ids_set(&["a2b"]),
            MessageDeletionScope::CurrentAndDescendants
        ),
        ids_set(&["a2b", "u3b"])
    );
}

#[test]
fn deletion_scopes_handle_empty_and_missing_selections() {
    let tree = vec![
        light("u1", ROOT_PARENT, Role::User, 0, true),
        light("a1", "u1", Role::Assistant, 0, true),
    ];
    let empty = HashSet::new();
    let missing = ids_set(&["missing"]);
    for scope in [
        MessageDeletionScope::CurrentKeepBranches,
        MessageDeletionScope::AllVersions,
        MessageDeletionScope::CurrentAndDescendants,
    ] {
        assert!(deletion_ids(&tree, &empty, scope).is_empty());
        assert!(deletion_ids(&tree, &missing, scope).is_empty());
    }
}

#[test]
fn descendant_ids_stops_on_cycles() {
    let tree = vec![
        light("a", "c", Role::User, 0, true),
        light("b", "a", Role::Assistant, 0, true),
        light("c", "b", Role::User, 0, true),
    ];
    assert_eq!(
        descendant_ids(&tree, &ids_set(&["a"])),
        ids_set(&["a", "b", "c"])
    );
}

#[test]
fn branch_position_uses_sorted_variant_positions_with_id_tiebreak() {
    let tree = vec![
        light("z", "p", Role::Assistant, 5, false),
        light("c", "p", Role::Assistant, 3, false),
        light("b", "p", Role::Assistant, 1, false),
        light("a", "p", Role::Assistant, 1, false),
        light("other-role", "p", Role::User, 0, false),
        light("other-parent", "q", Role::Assistant, 0, false),
    ];
    let position = |id: &str| {
        let message = tree.iter().find(|m| m.id == id).unwrap();
        branch_position(&tree, message)
    };
    assert_eq!(position("a"), (1, 4));
    assert_eq!(position("b"), (2, 4));
    assert_eq!(position("c"), (3, 4));
    assert_eq!(position("z"), (4, 4));
}
