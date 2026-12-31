//! Tool-contract UX and cross-chat memory gates shared by Kotlin/Swift (G8/G12).
//!
//! These rules used to live in Kotlin `ui/chat/ToolContractUx.kt`. They are pure
//! state derivations shared by the request side, the conversation-settings row and
//! the contract-repair entry, so iOS must not reimplement them:
//!
//! - **G8 memory gate**: admission requires contract allows memory (legacy counts
//!   as allowed; corrupt/fail-closed does not) AND global switch AND conversation
//!   switch AND a positive retrieval limit. The UI row's `checked` equals real
//!   admission; `toggleEnabled` is true only when flipping it can change admission;
//!   every blocked state carries a short reason.
//! - **Injection plan**: a prefetched result is only reused when the gate still
//!   passes at send time.
//! - **G12 repair UX**: only a corrupt/unsupported contract shows the repair entry;
//!   switching or an in-flight rebuild disables it. A rebuilt contract is installed
//!   in memory only after persistence succeeded and only while still on the target
//!   conversation. Legacy (no contract) is not an error.
//!
//! Wire contract is camelCase JSON. Malformed JSON, non-object roots, wrong field
//! types or unknown enum names return `None`.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum MemoryContract {
    Legacy,
    Allowed,
    Denied,
    Invalid,
}

impl MemoryContract {
    pub fn allows_memory(self) -> bool {
        matches!(self, MemoryContract::Legacy | MemoryContract::Allowed)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum MemoryUnavailableReason {
    GlobalOff,
    ContractDenied,
    ContractInvalid,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum MemoryInjectionPlan {
    Skip,
    UsePrefetched,
    Retrieve,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ToolContractRequest {
    /// Optional explicit contract classification; when absent it is derived from
    /// `snapshotAllowsMemory` + `invalid`.
    contract: Option<MemoryContract>,
    /// `None` = no persisted snapshot (legacy conversation).
    snapshot_allows_memory: Option<bool>,
    invalid: bool,
    global_enabled: bool,
    conversation_enabled: bool,
    switching: bool,
    limit: Option<i64>,
    /// Optional already-decided gate result for the injection-plan only. When
    /// absent, `injectionPlan` uses the gate computed by this plan.
    allowed: Option<bool>,
    has_prefetched: bool,
    rebuilding: bool,
    saved: bool,
    target_conversation_id: Option<String>,
    current_conversation_id: Option<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MemoryUi {
    visible: bool,
    checked: bool,
    toggle_enabled: bool,
    reason: Option<MemoryUnavailableReason>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct RepairUi {
    visible: bool,
    rebuild_enabled: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ToolContractPlan {
    memory_contract: MemoryContract,
    contract_allows_memory: bool,
    memory_allowed: bool,
    memory_ui: MemoryUi,
    injection_plan: MemoryInjectionPlan,
    repair: RepairUi,
    install_rebuilt: bool,
}

fn memory_contract(request: &ToolContractRequest) -> MemoryContract {
    if let Some(contract) = request.contract {
        return contract;
    }
    if request.invalid {
        return MemoryContract::Invalid;
    }
    match request.snapshot_allows_memory {
        None => MemoryContract::Legacy,
        Some(true) => MemoryContract::Allowed,
        Some(false) => MemoryContract::Denied,
    }
}

fn memory_allowed(request: &ToolContractRequest, contract: MemoryContract) -> bool {
    contract.allows_memory()
        && request.global_enabled
        && request.conversation_enabled
        && request.limit.unwrap_or(i64::MAX) > 0
}

fn memory_ui(
    request: &ToolContractRequest,
    contract: MemoryContract,
    allowed: bool,
) -> MemoryUi {
    if request.switching {
        // Before the target conversation is read, neither show the previous
        // conversation's conclusion nor allow flipping the switch.
        return MemoryUi {
            visible: true,
            checked: false,
            toggle_enabled: false,
            reason: None,
        };
    }
    let reason = if contract == MemoryContract::Invalid {
        Some(MemoryUnavailableReason::ContractInvalid)
    } else if contract == MemoryContract::Denied {
        Some(MemoryUnavailableReason::ContractDenied)
    } else if !request.global_enabled {
        Some(MemoryUnavailableReason::GlobalOff)
    } else {
        None
    };
    MemoryUi {
        visible: true,
        checked: allowed,
        toggle_enabled: contract.allows_memory() && request.global_enabled,
        reason,
    }
}

fn injection_plan(request: &ToolContractRequest, allowed: bool) -> MemoryInjectionPlan {
    let usable = request.allowed.unwrap_or(allowed);
    if !usable {
        MemoryInjectionPlan::Skip
    } else if request.has_prefetched {
        MemoryInjectionPlan::UsePrefetched
    } else {
        MemoryInjectionPlan::Retrieve
    }
}

/// Assemble the G8/G12 decision plan for one host snapshot (camelCase JSON).
pub fn plan(request_json: &str) -> Option<String> {
    let value: serde_json::Value = serde_json::from_str(request_json).ok()?;
    if !value.is_object() {
        return None;
    }
    let request: ToolContractRequest = serde_json::from_value(value).ok()?;
    let contract = memory_contract(&request);
    let allowed = memory_allowed(&request, contract);
    let repair_visible = request.invalid && !request.switching;
    let install_rebuilt = request.saved
        && match (
            request.target_conversation_id.as_deref(),
            request.current_conversation_id.as_deref(),
        ) {
            (None, _) => true,
            (Some(target), Some(current)) => target == current,
            (Some(_), None) => false,
        };
    let output = ToolContractPlan {
        memory_contract: contract,
        contract_allows_memory: contract.allows_memory(),
        memory_allowed: allowed,
        memory_ui: memory_ui(&request, contract, allowed),
        injection_plan: injection_plan(&request, allowed),
        repair: RepairUi {
            visible: repair_visible,
            rebuild_enabled: repair_visible && !request.rebuilding,
        },
        install_rebuilt,
    };
    serde_json::to_string(&output).ok()
}

#[cfg(test)]
#[path = "tool_contract_tests.rs"]
mod tests;
