//! Image-generation intent and tool-exposure rules (Round 208).
//!
//! Rust owns the bilingual request classification, "non-execution" guardrails,
//! explicit-request narrowing and tool-offer decision. Kotlin keeps only the enum
//! and thin JNI wrappers so tool exposure and execution cannot diverge.

use regex::{Regex, RegexBuilder};
use serde::Deserialize;
use serde_json::{json, Value};
use std::sync::OnceLock;

const ZH_REQUEST: &str =
    r#"^(?:(?:请问|请|帮我|给我|帮忙|能不能|可不可以|可以|能|麻烦|我想要|我想|你)\s*)*"#;
const EN_REQUEST: &str = r#"^(?:(?:please|can you|could you|would you)\s+)*"#;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Intent {
    None,
    Capability,
    Create,
    Edit,
}

impl Intent {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::None => "NONE",
            Self::Capability => "CAPABILITY",
            Self::Create => "CREATE",
            Self::Edit => "EDIT",
        }
    }

    fn parse(value: &str) -> Option<Self> {
        match value {
            "NONE" => Some(Self::None),
            "CAPABILITY" => Some(Self::Capability),
            "CREATE" => Some(Self::Create),
            "EDIT" => Some(Self::Edit),
            _ => None,
        }
    }
}

fn ci(pattern: &str) -> Regex {
    // Java's `\b`, `\s` and `\S` are ASCII by default (Kotlin Regex does not enable
    // UNICODE_CHARACTER_CLASS); keep that boundary contract so mixed Chinese/English
    // turns classify the same as before. `.` and literals stay Unicode-aware.
    let pattern = pattern
        .replace(r"\s", r"(?-u:\s)")
        .replace(r"\S", r"[^ \t\n\x0B\f\r]")
        .replace(r"\b", r"(?-u:\b)");
    RegexBuilder::new(&pattern)
        .case_insensitive(true)
        .build()
        .expect("valid image-intent regex")
}

macro_rules! ci_regex {
    ($name:ident, $pattern:expr) => {
        fn $name() -> &'static Regex {
            static CELL: OnceLock<Regex> = OnceLock::new();
            CELL.get_or_init(|| ci($pattern))
        }
    };
}

ci_regex!(
    informational,
    concat!(
        r#"^(?:(?:请|帮我|能不能|可以)\s*)*(?:不要|别|不必|不需要|不用|没让你|没有让你|谁让你|为什么要|怎么才能|如何|怎么(?:画|生成)|"#,
        r#"解释|分析|点评|描述|教我|告诉我|给我.{0,12}(?:提示词|教程)|写.{0,12}提示词)|"#,
        r#"^(?:please\s+)?(?:don't|do not|didn't ask|why did you|who asked|how (?:to|do|can I)|explain|describe|analy[sz]e|write me a prompt)\b"#,
    )
);

ci_regex!(
    capability,
    concat!(
        r#"^(?:请问[，, ]*)?(?:你\s*)?(?:现在|还|真的)*(?:可以|能不能|能|会不会|会)\s*(?:直接)?(?:生图|(?:生成|画|绘制|编辑|修改)\s*(?:图片|图像|照片|图))\s*(?:吗|么|嘛|不)?[？?。！! ]*$|"#,
        r#"^(?:你)?(?:为什么|怎么)(?:现在)?(?:不|没).*?(?:生图|生成图片|画图)|"#,
        r#"^(?:你)?(?:刚才)?(?:不(?:是(?:说)?)?|没)(?:有|能|会|可以)\s*(?:生图(?:工具)?|生成图片|画图)\s*(?:吗|么|嘛)?[？?。！! ]*$|"#,
        r#"^(?:can|could|do) you (?:still )?(?:generate|create|draw|edit) (?:an? )?(?:images?|pictures?|photos?)[?.! ]*$"#,
    )
);

fn create_image() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        ci(&[
            ZH_REQUEST,
            r#"(?:(?:生成|绘制|画出|画|创作|制作|设计|做|来|给我)\s*.{0,100}(?:图片|图像|照片|插[图画]|头像|壁纸|封面|图标|配图|海报|肖像|证件照|图)|"#,
            r#"(?:画(?:出)?|绘制|生成|来|给我)\s*(?:一|两|几)?\s*(?:张|幅)\s*\S|"#,
            r#"(?:生成|画(?:出)?|绘制)\s*(?:一个|一位|一只|一头|一匹|一座|一栋|一片|一群|一朵|一棵)\s*\S)|"#,
            EN_REQUEST,
            r#"(?:(?:draw|paint|illustrate)\s+\S|"#,
            r#"(?:generate|create|design|make)\s+.{0,100}\b(?:image|picture|photo|illustration|avatar|wallpaper|cover|icon|poster|portrait)\b)"#,
        ]
        .concat())
    })
}

ci_regex!(
    non_image_output,
    concat!(
        r#"(?:生成|制作|设计|做|给我|画出|画)\s*(?:一[个份段篇套组条张幅]?|几[个份段篇套组条]?)?\s*(?:代码|脚本|程序|算法|表格|表单|统计表|流程图|思维导图|示意图|架构图|文案|文章|故事|报告|小说|提示词|描述|视频|音频|计划|方案|函数|模型|链接)|"#,
        r#"\b(?:generate|create|design|make|draw)\s+(?:(?:a|an|the|some)\s+)?(?:prompt|caption|story|article|report|text|code|script|table|diagram|flowchart|video|plan)\b|"#,
        r#"(?:只要|只写|只给|只提供|只需|写成|改成)\s*(?:文字|文本|提示词|文案|描述)|(?:^|[，,。；; ]+)(?:不要|不用|无需|不必)\s*(?:生图|生成图片|画图)|"#,
        r#"(?:生成|做|画|给我)[^，。；]{0,40}(?:代码|程序|函数|提示词|教程|摘要|脚本)|\b(?:image|art|drawing|photo) prompts?\b"#,
    )
);

fn contextual_edit() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        ci(&[
            ZH_REQUEST,
            r#"(?:(?:把|将|让)\s*(?:它|这[张个幅]|那[张个幅]|(?:上|刚才的?)(?:一)?[张幅]|(?:图片|图像|照片|背景|颜色|画面)).{0,30}?(?:改|调整|变|转[化换]?成|换|加|删|移除|修|扩展|重绘|裁|调)|"#,
            r#"(?:重画|重绘|重新(?:画|生成)|再(?:画|生成|来)一[张幅]|换个(?:风格|背景|颜色)|改成|换成|调亮|调暗|变亮|变暗|去掉背景)|"#,
            r#"(?:人|人物|主体|背景)?(?:画错了|弄错了).{0,24}(?:应该是|换成|改成))|"#,
            EN_REQUEST,
            r#"(?:(?:edit|modify|redraw|regenerate)\b|"#,
            r#"(?:make|turn|change|convert)\s+(?:it|this|that|the (?:image|picture|photo)|the background)\s+\S|"#,
            r#"(?:remove|replace|change)\s+(?:the background|the colors)|(?:try|make) another (?:version|one))"#,
        ]
        .concat())
    })
}

fn voice_punctuation() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        Regex::new(r#"[。！？.!?，,；; \t\n\x0B\f\r]+"#).expect("valid punctuation regex")
    })
}

ci_regex!(
    earlier_image_mention,
    concat!(
        r#"(?:这|那|上(?:一)?|刚才(?:生成|画|做)?的?)[张幅]?(?:图片|图像|照片|图)|(?:图片|图像|照片|画面)(?:里|中|上的)|"#,
        r#"(?:上一张|刚才那张)(?:[，。？！、 \t\n\x0B\f\r]|$)|(?:这个人|它)(?:是|看起来|长什么样)|"#,
        r#"\b(?:this|that|the (?:previous|last|generated)) (?:image|picture|photo)\b"#,
    )
);

fn definite_creation() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        ci(&[
            ZH_REQUEST,
            r#"(?:(?:生成|画出?|绘制)\s*.{0,80}(?:图片|图像|照片|证件照|插画|海报|头像|壁纸)|"#,
            EN_REQUEST,
            r#"(?:generate|create|draw|paint)\s+(?:a |an )?(?:image|picture|photo|illustration|portrait|poster)\b)"#,
        ]
        .concat())
    })
}

fn fresh_image() -> &'static Regex {
    static CELL: OnceLock<Regex> = OnceLock::new();
    CELL.get_or_init(|| {
        ci(&[
            ZH_REQUEST,
            r#"(?:重新\s*)?(?:生成|画出?|绘制)\s*(?:一|两|几)?\s*[张幅]\s*\S"#,
        ]
        .concat())
    })
}

/// Known non-execution requests are a guardrail, not an allowlist of image prompts.
pub fn blocks_execution(text: &str) -> bool {
    let turn = text.trim();
    turn.is_empty()
        || informational().is_match(turn)
        || capability().is_match(turn)
        || non_image_output().is_match(turn)
}

pub fn mentions_recent_generated_image(text: &str) -> bool {
    earlier_image_mention().is_match(text)
}

pub fn requests_contextual_image_edit(text: &str) -> bool {
    image_generation_intent(text, true) == Intent::Edit
}

/// The broader candidate rules expose tools but must not force a potentially billable request.
pub fn is_definite_image_creation(text: &str) -> bool {
    image_generation_intent(text, false) == Intent::Create
        && definite_creation().is_match(text.trim())
}

/// Direct execution is narrower than tool exposure and never relies on the model's prose.
pub fn is_explicit_image_request(text: &str, intent: Intent) -> bool {
    match intent {
        Intent::Create => is_definite_image_creation(text) || fresh_image().is_match(text.trim()),
        Intent::Edit => mentions_recent_generated_image(text),
        _ => false,
    }
}

pub fn should_offer_image_tool(image_route_available: bool, intent: Intent) -> bool {
    image_route_available && matches!(intent, Intent::Create | Intent::Edit)
}

/// History only resolves an edit/retry reference; it cannot create new intent on its own.
pub fn image_generation_intent(text: &str, has_reference: bool) -> Intent {
    let turn = text.trim();
    if turn.is_empty() || informational().is_match(turn) {
        return Intent::None;
    }
    if capability().is_match(turn) {
        return Intent::Capability;
    }
    if non_image_output().is_match(turn) {
        return Intent::None;
    }
    let normalized = voice_punctuation().replace_all(turn, " ");
    if fresh_image().is_match(&normalized) && !mentions_recent_generated_image(turn) {
        return Intent::Create;
    }
    if contextual_edit().is_match(&normalized) {
        return if has_reference {
            Intent::Edit
        } else {
            Intent::None
        };
    }
    if create_image().is_match(&normalized) {
        return Intent::Create;
    }
    Intent::None
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanInput {
    op: String,
    text: String,
    has_reference: bool,
    intent: Option<String>,
    image_route_available: bool,
}

pub fn plan(input_json: &str) -> Option<String> {
    let input: PlanInput = serde_json::from_str(input_json).ok()?;
    let result: Value = match input.op.as_str() {
        "analyze" => {
            let intent = image_generation_intent(&input.text, input.has_reference);
            json!({
                "intent": intent.as_str(),
                "blocksExecution": blocks_execution(&input.text),
                "definiteCreation": is_definite_image_creation(&input.text),
                "contextualEdit": requests_contextual_image_edit(&input.text),
                "recentImage": mentions_recent_generated_image(&input.text),
            })
        }
        "explicit" => {
            let intent = Intent::parse(input.intent.as_deref()?)?;
            json!(is_explicit_image_request(&input.text, intent))
        }
        "shouldOffer" => {
            let intent = Intent::parse(input.intent.as_deref()?)?;
            json!(should_offer_image_tool(input.image_route_available, intent))
        }
        _ => return None,
    };
    serde_json::to_string(&result).ok()
}

#[cfg(test)]
#[path = "image_intent_tests.rs"]
mod tests;
