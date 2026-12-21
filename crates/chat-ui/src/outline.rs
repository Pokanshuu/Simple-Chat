//! Project a sequence of rows into a section navigator. No text or IDs needed.
#[derive(Debug, Copy, Clone)]
pub struct Row {
    pub heading: bool,
    pub hidden: bool,
    pub starred: bool,
}
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
pub struct Section {
    pub index: usize,
    pub starred: bool,
}

/// Hidden headings (deleted navigation bridges) end the preceding section but
/// cannot be jumped to. Never attribute their replies to an unrelated question.
pub fn sections(rows: impl IntoIterator<Item = Row>) -> Vec<Section> {
    let mut result = Vec::new();
    let mut active = false;
    for (index, row) in rows.into_iter().enumerate() {
        if row.heading {
            active = !row.hidden;
            if active {
                result.push(Section {
                    index,
                    starred: row.starred,
                });
            }
        } else if active && row.starred && !row.hidden {
            if let Some(section) = result.last_mut() {
                section.starred = true;
            }
        }
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    const QUESTION: Row = Row {
        heading: true,
        hidden: false,
        starred: false,
    };
    const ANSWER: Row = Row {
        heading: false,
        hidden: false,
        starred: true,
    };
    #[test]
    fn trailing_stars_belong_to_nearest_heading() {
        assert_eq!(
            sections([ANSWER, QUESTION, QUESTION, ANSWER, ANSWER, QUESTION]),
            [
                Section {
                    index: 1,
                    starred: false
                },
                Section {
                    index: 2,
                    starred: true
                },
                Section {
                    index: 5,
                    starred: false
                }
            ]
        );
        assert!(sections([ANSWER]).is_empty());
    }
    #[test]
    fn invisible_headings_are_boundaries_not_jump_targets() {
        assert_eq!(
            sections([
                QUESTION,
                Row {
                    hidden: true,
                    ..QUESTION
                },
                ANSWER,
                Row {
                    starred: true,
                    ..QUESTION
                }
            ]),
            [
                Section {
                    index: 0,
                    starred: false
                },
                Section {
                    index: 3,
                    starred: true
                }
            ]
        );
    }
}
