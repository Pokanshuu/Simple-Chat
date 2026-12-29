package com.simplechat.app.data

import com.simplechat.app.BuildConfig

/** Both Android and the Rust target's JVM tests require the actual native library. */
internal object NativeCore {
    val enabled = BuildConfig.RUST_ENABLED
    init { if (enabled) System.loadLibrary("android_bridge") }
    external fun rippleFrame(
        width: Float, height: Float, x: Float, y: Float, ageMs: Float, releasedAt: Float, output: FloatArray,
    ): Int
    external fun treeIndices(metadata: String, op: Int): IntArray?
    external fun messageTreeQuery(requestJson: String): String?
    external fun messageTrashPlanChange(requestJson: String): String?
    external fun messageTrashPlanDelete(requestJson: String): String?
    external fun conversationForkPlan(requestJson: String): String?
    external fun requestOrderingPlan(requestJson: String): String?
    external fun toolPolicyPlan(requestJson: String): String?
    external fun toolContextPlan(requestJson: String): String?
    external fun compactionPlan(requestJson: String): String?
    external fun compactionBatchNew(requestJson: String): Long
    external fun compactionBatchCall(handle: Long, requestJson: String): String?
    external fun compactionBatchFree(handle: Long)
    external fun crossChatMemoryNew(requestJson: String): Long
    external fun crossChatMemoryCall(handle: Long, requestJson: String): String?
    external fun crossChatMemoryFree(handle: Long)
    external fun crossChatMemoryPlan(requestJson: String): String?
    external fun anthropicTurnsPlan(requestJson: String): String?
    external fun anthropicContentPlan(requestJson: String): String?
    external fun anthropicSamplingPlan(requestJson: String): String?
    external fun anthropicRequestPlan(requestJson: String): String?
    external fun composerView(
        hasText: Boolean, hasContent: Boolean, attachments: Int, allowed: Boolean, generating: Boolean,
        recording: Boolean, voice: Boolean, expanded: Boolean, focused: Boolean, lines: Int,
        thinking: Boolean, search: Boolean,
    ): Int
    external fun tokenWeight(text: String): Long
    external fun decodePayload(data: String): String?
    external fun renderRanges(source: String): IntArray?
    external fun preview(source: String, limit: Int): String?
    external fun followStep(remaining: Float, nanos: Long): Float
    external fun thumbFraction(previous: Float, raw: Float, scrolling: Boolean, growing: Boolean): Float
    external fun revealCredit(pending: Int, nanos: Long, fraction: Double): Double
    external fun cooldown(cost: Long): Long
    external fun previewRow(unit: Float, count: Int): Int
    external fun switchPosition(origin: Float, distance: Float): Float
    external fun fluentAcrylicRecipe(dark: Boolean, strength: Float): FloatArray?
    external fun sliderValue(min: Float, max: Float, step: Float, position: Float, trackStart: Float, trackEnd: Float): Float
    external fun followDecision(remaining: Float, frameNanos: Long, detached: Boolean, canScrollForward: Boolean): Float
    external fun popupLayout(anchorX: Float, anchorY: Float, anchorWidth: Float, anchorHeight: Float, viewportWidth: Float, viewportHeight: Float, popupWidth: Float, popupHeight: Float, side: Int, align: Int, offset: Float, margin: Float): FloatArray?

    // Rust-owned shell state machine (chat-ui::shell). Handles are opaque,
    // process-local ids; 0 means creation failed and every call rejects it.
    external fun shellNew(restoreJson: String?): Long
    external fun shellFree(handle: Long)
    external fun shellDispatch(handle: Long, eventJson: String): String?
    external fun shellSnapshot(handle: Long): String?

    // Rust-owned composer UI state machine (chat-ui::composer_ui): input panel,
    // expanded composer, image mode/aspect/model. Same opaque process-local
    // handle contract as shell; ids are scoped to the composer registry.
    external fun composerUiNew(restoreJson: String?): Long
    external fun composerUiFree(handle: Long)
    external fun composerUiDispatch(handle: Long, eventJson: String): String?
    external fun composerUiSnapshot(handle: Long): String?

    // Rust-owned multi-select state machine (chat-ui::selection): owner,
    // active mode and selected ids shared by the drawer and favorites page.
    // Same opaque process-local handle contract as shell; ids are scoped to
    // the selection registry and never alias the other two.
    external fun selectionNew(restoreJson: String?): Long
    external fun selectionFree(handle: Long)
    external fun selectionDispatch(handle: Long, eventJson: String): String?
    external fun selectionSnapshot(handle: Long): String?

    // Rust-owned chat share / multi-select delete group selection
    // (chat-ui::share_selection): active mode and selected share-group ids.
    // Same opaque process-local handle contract as shell; ids are scoped to
    // the share-selection registry and never alias the other three. The
    // `close` event resets state without releasing the handle; `shareSelectionFree`
    // releases it.
    external fun shareSelectionNew(restoreJson: String?): Long
    external fun shareSelectionFree(handle: Long)
    external fun shareSelectionDispatch(handle: Long, eventJson: String): String?
    external fun shareSelectionSnapshot(handle: Long): String?

    // Rust-owned history-search page lifecycle (chat-ui::history_search):
    // query, page limit, loading/hasMore/failed flags and the generation token
    // that rejects stale database answers. Same opaque process-local handle
    // contract as shell; ids are scoped to the history-search registry and
    // never alias the other four. The hits payload and Room searches stay in
    // Kotlin.
    external fun historySearchNew(restoreJson: String?): Long
    external fun historySearchFree(handle: Long)
    external fun historySearchDispatch(handle: Long, eventJson: String): String?
    external fun historySearchSnapshot(handle: Long): String?

    // Rust-owned favorites-page UI state (chat-ui::favorites_ui): the raw
    // search query, the active folder filter and the generation token that
    // rejects stale searchFavorites answers. Same opaque process-local handle
    // contract as shell; ids are scoped to the favorites-ui registry and never
    // alias the other five. The results payload and Room searches stay in
    // Kotlin.
    external fun favoritesUiNew(restoreJson: String?): Long
    external fun favoritesUiFree(handle: Long)
    external fun favoritesUiDispatch(handle: Long, eventJson: String): String?
    external fun favoritesUiSnapshot(handle: Long): String?

    // Rust-owned settings-page navigation state (chat-ui::settings_nav): the
    // current page, the remembered API-profile editor id and the service-page
    // visit counter that drives a fresh visit. Same opaque process-local handle
    // contract as shell; ids are scoped to the settings-nav registry and never
    // alias the other six. The settings payload, dialogs and all page content
    // stay in Kotlin.
    external fun settingsNavNew(restoreJson: String?): Long
    external fun settingsNavFree(handle: Long)
    external fun settingsNavDispatch(handle: Long, eventJson: String): String?
    external fun settingsNavSnapshot(handle: Long): String?

    // Rust-owned onboarding-wizard UI state (chat-ui::onboarding): the current
    // step, raw API key, model/theme/import-mode selections, backup-import
    // flags and the Round-8 cross-chat-memory / thinking-display switches.
    // Same opaque process-local handle contract as shell; ids are scoped to
    // the onboarding registry and never alias the other seven. The transient
    // busy/error/pendingFile values, file I/O, key verification and the
    // SettingsStore writes in finish() stay in Kotlin.
    external fun onboardingNew(restoreJson: String?): Long
    external fun onboardingFree(handle: Long)
    external fun onboardingDispatch(handle: Long, eventJson: String): String?
    external fun onboardingSnapshot(handle: Long): String?

    // Rust-owned chat-page selection / draft-ownership state
    // (chat-ui::chat_selection): the conversation that owns the composer
    // (`composerOwner`), per-message delete multi-select mode
    // (`deleteSelectionMode`) and the message owning the active text selection
    // (`textSelectionMessageId`). Same opaque process-local handle contract as
    // shell; ids are scoped to the chat-selection registry and never alias the
    // other eight. The `close` event resets the snapshot without releasing the
    // handle; `chatSelectionFree` releases it. Compose `SelectionState`,
    // messages, drafts and the share/delete group selection stay in Kotlin.
    external fun chatSelectionNew(restoreJson: String?): Long
    external fun chatSelectionFree(handle: Long)
    external fun chatSelectionDispatch(handle: Long, eventJson: String): String?
    external fun chatSelectionSnapshot(handle: Long): String?

    // Rust-owned composer edit-session state (chat-ui::composer_edit): the
    // active edit target id / pre-edit draft / edit text and per-conversation
    // parked edit drafts. Independent 11th handle registry; `composerEditFree`
    // releases the handle while the `close` event only resets the snapshot.
    external fun composerEditNew(restoreJson: String?): Long
    external fun composerEditFree(handle: Long)
    external fun composerEditDispatch(handle: Long, eventJson: String): String?
    external fun composerEditSnapshot(handle: Long): String?

    // Rust-owned per-message thinking-panel overrides
    // (chat-ui::thinking_overrides): insertion-ordered messageId -> expanded
    // pins with oldest-eviction at capacity 1000. Independent 12th handle
    // registry; `thinkingOverridesFree` releases the handle.
    external fun thinkingOverridesNew(restoreJson: String?): Long
    external fun thinkingOverridesFree(handle: Long)
    external fun thinkingOverridesDispatch(handle: Long, eventJson: String): String?
    external fun thinkingOverridesSnapshot(handle: Long): String?

    // Rust-owned chat in-conversation search navigation state
    // (chat-ui::chat_search): active target (message id/query/request token/
    // ready/reasoningMatch) + monotonic request counter. Independent 13th
    // handle registry; `chatSearchFree` releases the handle.
    external fun chatSearchNew(restoreJson: String?): Long
    external fun chatSearchFree(handle: Long)
    external fun chatSearchDispatch(handle: Long, eventJson: String): String?
    external fun chatSearchSnapshot(handle: Long): String?

    // Rust-owned one-shot path-rebuild scroll anchoring
    // (chat-ui::path_scroll): pending visible-row candidates (replacement
    // priority: branch/footer row, mapped replacement, remaining rows; or
    // deletion's first surviving visible row) plus the single resolved signed
    // scroll request. Independent 14th handle registry; `pathScrollFree`
    // releases the handle.
    external fun pathScrollNew(restoreJson: String?): Long
    external fun pathScrollFree(handle: Long)
    external fun pathScrollDispatch(handle: Long, eventJson: String): String?
    external fun pathScrollSnapshot(handle: Long): String?

    // Rust-owned history-drawer modal target (chat-ui::history_overlays):
    // at most one active rename / single-delete / batch-delete confirmation,
    // carrying only the target conversation id. Independent 15th handle
    // registry; `historyOverlayFree` releases the handle.
    external fun historyOverlayNew(restoreJson: String?): Long
    external fun historyOverlayFree(handle: Long)
    external fun historyOverlayDispatch(handle: Long, eventJson: String): String?
    external fun historyOverlaySnapshot(handle: Long): String?

    // Rust-owned chat dialog targets (chat-ui::chat_overlays): single-message
    // delete / AI edit / favorite-folder sheet target ids plus the batch-delete
    // confirmation flag. Independent 16th handle registry; `chatOverlayFree`
    // releases the handle.
    external fun chatOverlayNew(restoreJson: String?): Long
    external fun chatOverlayFree(handle: Long)
    external fun chatOverlayDispatch(handle: Long, eventJson: String): String?
    external fun chatOverlaySnapshot(handle: Long): String?

    // Rust-owned chat transient status (chat-ui::chat_status): attach/speech
    // error banners, in-flight remote upload count and voice flags. Independent
    // 17th handle registry; `chatStatusFree` releases the handle.
    external fun chatStatusNew(restoreJson: String?): Long
    external fun chatStatusFree(handle: Long)
    external fun chatStatusDispatch(handle: Long, eventJson: String): String?
    external fun chatStatusSnapshot(handle: Long): String?

    // Rust-owned ChatViewModel notices (chat-ui::chat_notices): banner,
    // image/retry skip notices and model hint. Independent handle registry;
    // `chatNoticesFree` releases the handle.
    external fun chatNoticesNew(restoreJson: String?): Long
    external fun chatNoticesFree(handle: Long)
    external fun chatNoticesDispatch(handle: Long, eventJson: String): String?
    external fun chatNoticesSnapshot(handle: Long): String?

    // Rust-owned ChatViewModel runtime flags (chat-ui::chat_runtime_state):
    // path revision, switching/compacting/streaming/refreshing flags and
    // compaction status. Independent handle registry.
    external fun chatRuntimeNew(restoreJson: String?): Long
    external fun chatRuntimeFree(handle: Long)
    external fun chatRuntimeDispatch(handle: Long, eventJson: String): String?
    external fun chatRuntimeSnapshot(handle: Long): String?

    // Rust-owned ChatViewModel loading indicator state (chat-ui::chat_loading_state):
    // message id + phrase pair. The theme-color preference lives in StoredSettings.
    external fun chatLoadingNew(restoreJson: String?): Long
    external fun chatLoadingFree(handle: Long)
    external fun chatLoadingDispatch(handle: Long, eventJson: String): String?
    external fun chatLoadingSnapshot(handle: Long): String?

    // Rust-owned ChatViewModel boolean flags (chat-ui::chat_flags_state):
    // pending/opened conversation-memory flags. StoredSettings owns TTS/time/hold flags.
    external fun chatFlagsNew(restoreJson: String?): Long
    external fun chatFlagsFree(handle: Long)
    external fun chatFlagsDispatch(handle: Long, eventJson: String): String?
    external fun chatFlagsSnapshot(handle: Long): String?

    // Rust-owned ChatViewModel text fields (chat-ui::chat_text_state): active
    // conversation id/title. TTS voice and third-party route live in StoredSettings.
    external fun chatTextNew(restoreJson: String?): Long
    external fun chatTextFree(handle: Long)
    external fun chatTextDispatch(handle: Long, eventJson: String): String?
    external fun chatTextSnapshot(handle: Long): String?

    // Rust-owned ChatViewModel transient usage/optimistic-search state
    // (chat-ui::chat_transient_state): last request usage + pending search switch.
    external fun chatTransientNew(restoreJson: String?): Long
    external fun chatTransientFree(handle: Long)
    external fun chatTransientDispatch(handle: Long, eventJson: String): String?
    external fun chatTransientSnapshot(handle: Long): String?

    // Rust-owned active compaction snapshot (chat-ui::chat_compaction_state).
    external fun chatCompactionNew(restoreJson: String?): Long
    external fun chatCompactionFree(handle: Long)
    external fun chatCompactionDispatch(handle: Long, eventJson: String): String?
    external fun chatCompactionSnapshot(handle: Long): String?

    // Rust-owned preset prompt list snapshot (chat-ui::chat_presets_state).
    external fun chatPresetsNew(restoreJson: String?): Long
    external fun chatPresetsFree(handle: Long)
    external fun chatPresetsDispatch(handle: Long, eventJson: String): String?
    external fun chatPresetsSnapshot(handle: Long): String?

    // Rust-owned available model catalog snapshot (chat-ui::chat_models_state).
    external fun chatModelsNew(restoreJson: String?): Long
    external fun chatModelsFree(handle: Long)
    external fun chatModelsDispatch(handle: Long, eventJson: String): String?
    external fun chatModelsSnapshot(handle: Long): String?

    // Speech playback drain predicates (chat-ui::speech_drain).
    external fun speechPendingPlaybackFrames(writtenFrames: Long, playedFrames: Long): Long
    external fun speechDrainBudgetMs(remainingFrames: Long): Long
    external fun speechPrepareForSpeech(markdown: String): String
    // Voice API readiness / speech endpoint/payload / safe audio URL (chat-ui::voice_rules).
    external fun voiceIsConfigured(
        enabled: Boolean,
        baseUrl: String,
        chatBaseUrl: String,
        reuseChatKey: Boolean,
        chatKey: String,
        encryptedKey: String,
    ): Boolean
    external fun voiceSpeechEndpoint(adapter: String, baseUrl: String, chatBaseUrl: String): String
    external fun voiceSpeechPayload(adapter: String, text: String, voiceName: String, model: String): String
    external fun voiceSecureUrl(url: String): String
    external fun voiceFailureReason(adapter: String, statusCode: Int, body: String): String
    external fun voiceDashScopeAudioUrl(body: String): String?
    external fun voiceCatalog(adapter: String): String
    external fun voiceAdapterLabel(adapter: String): String
    external fun voiceLabelOf(adapter: String, id: String, labelsJson: String): String
    external fun voiceQwenPreset(): String
    external fun voiceMergeBuiltIns(
        adapter: String, voicesJson: String, customVoicesJson: String, labelsJson: String,
    ): String
    external fun voiceDescribe(requestJson: String): String
    // ChatRepository text rules (chat-ui::repository_text_rules).
    external fun repositoryDraftForStorage(text: String, maxChars: Int): String?
    external fun repositoryTitleForStorage(title: String): String?
    // Rust-owned conversation settings snapshot (chat-ui::chat_conversation_settings_state).
    external fun chatConversationSettingsNew(restoreJson: String?): Long
    external fun chatConversationSettingsFree(handle: Long)
    external fun chatConversationSettingsDispatch(handle: Long, eventJson: String): String?
    external fun chatConversationSettingsSnapshot(handle: Long): String?
    // Rust-owned StoredSettings root snapshot + endpoint/catalog change state
    // (chat-ui::chat_stored_settings_state).
    external fun chatStoredSettingsNew(restoreJson: String?): Long
    external fun chatStoredSettingsFree(handle: Long)
    external fun chatStoredSettingsDispatch(handle: Long, eventJson: String): String?
    external fun chatStoredSettingsSnapshot(handle: Long): String?
    // Rust-owned visible message list root (chat-ui::chat_messages_state).
    external fun chatMessagesNew(restoreJson: String?): Long
    external fun chatMessagesFree(handle: Long)
    external fun chatMessagesDispatch(handle: Long, eventJson: String): String?
    external fun chatMessagesSnapshot(handle: Long): String?
    // Built-in preset reconciliation business (chat-ui::preset_reconcile).
    external fun presetReconcileFingerprint(name: String, content: String): String
    external fun presetReconcilePlan(requestJson: String): String?
    // Frozen agent-session contract codec (chat-ui::agent_session).
    external fun agentSessionEncode(snapshotJson: String): String?
    external fun agentSessionParse(raw: String): String
    // Rust-owned active frozen agent-session snapshot + invalid flag.
    external fun chatAgentSessionNew(restoreJson: String?): Long
    external fun chatAgentSessionFree(handle: Long)
    external fun chatAgentSessionDispatch(handle: Long, eventJson: String): String?
    external fun chatAgentSessionSnapshot(handle: Long): String?
    // Rust-owned context usage snapshot (chat-ui::chat_context_stats_state).
    external fun chatContextStatsNew(restoreJson: String?): Long
    external fun chatContextStatsFree(handle: Long)
    external fun chatContextStatsDispatch(handle: Long, eventJson: String): String?
    external fun chatContextStatsSnapshot(handle: Long): String?
    // Favorite content normalization (chat-ui::favorite_content).
    external fun favoritePreview(text: String): String
    external fun favoriteNormalizeName(raw: String): String?
    external fun favoriteEncodeNames(namesJson: String): String?
    external fun favoriteDecodeNames(raw: String): String
    // PCM frame writer / pre-roll gate business (chat-ui::pcm_business).
    external fun speechPcmWriterNew(): Long
    external fun speechPcmWriterFree(handle: Long)
    external fun speechPcmWriterFeed(handle: Long, buffer: ByteArray, length: Int): String?
    external fun speechPcmWriterCommit(handle: Long, bytes: Int)
    external fun speechPcmWriterBytesWritten(handle: Long): Long
    external fun speechPcmGateNew(preRollBytes: Int): Long
    external fun speechPcmGateFree(handle: Long)
    external fun speechPcmGateWrite(handle: Long, buffer: ByteArray, offset: Int, length: Int): String?
    external fun speechPcmGateFinish(handle: Long): String?
    external fun speechPcmGateIsStarted(handle: Long): Boolean
    // SettingsStore model-id list codec (chat-ui::settings_model_ids).
    external fun settingsModelIdsEncode(idsJson: String): String
    external fun settingsModelIdsDecode(raw: String): String
    // Raw DataStore preferences -> StoredSettings wire JSON (chat-ui::settings_decode).
    external fun settingsDecode(payloadJson: String): String?
    // API-profile registry transaction plan -> DataStore patches, plus profile lookup.
    external fun settingsProfilesPlan(requestJson: String): String?
    external fun settingsConnectionPlan(requestJson: String): String?
    external fun settingsAppearancePlan(requestJson: String): String?
    external fun settingsThemePlan(requestJson: String): String?
    external fun settingsBehaviorPlan(requestJson: String): String?
    external fun settingsConfigPlan(requestJson: String): String?
    external fun settingsProfileGet(requestJson: String): String?
    // Endpoint routing rules (chat-ui::settings_routing): protocol selection,
    // official endpoint detection and legacy model-id aliasing.
    external fun apiStyleResolve(providerKind: String, configuredId: String, baseUrl: String): String
    external fun isOfficialDeepSeekEndpoint(baseUrl: String): Boolean
    external fun isOfficialOpenAiEndpoint(baseUrl: String): Boolean
    external fun effectiveModelId(baseUrl: String, modelId: String): String
    // Endpoint URL assembly and Service API path validation (chat-ui::endpoint_rules).
    external fun officialChatRoot(baseUrl: String): String?
    external fun openAiVersionedBase(baseUrl: String): String
    external fun chatCompletionsUrl(baseUrl: String): String
    external fun modelsUrl(baseUrl: String): String
    external fun supportsAnthropicPromptCaching(baseUrl: String): Boolean
    external fun serviceApiEndpoint(chatBaseUrl: String, configuredBaseUrl: String, path: String): String?
    // Anthropic/Responses URL builders and model discovery plan (chat-ui::api_endpoint_rules).
    external fun claudeVersionFor(baseUrl: String): String?
    external fun anthropicMessagesUrl(baseUrl: String): String
    external fun responsesUrl(baseUrl: String): String?
    external fun modelListingPlan(baseUrl: String, apiKey: String, apiStyle: String): String?
    // OpenAI model normalization / search tool support / search-route resolution (chat-ui::search_route).
    external fun normalizedOpenAiModel(model: String): String
    external fun usesAutomaticOpenAiSearch(model: String, style: String): Boolean
    external fun supportsOpenAiSearchTool(baseUrl: String, model: String, style: String): Boolean
    external fun agentSearchRouteResolve(
        baseUrl: String,
        model: String,
        style: String,
        imageTool: Boolean,
        independent: Boolean,
    ): String
    external fun searchApiConfigured(
        enabled: Boolean,
        reuseChatKey: Boolean,
        chatKeyPresent: Boolean,
        encryptedKeyPresent: Boolean,
        chatBaseUrl: String,
        configuredBaseUrl: String,
        searchPath: String,
    ): Boolean
    external fun officialFlash(baseUrl: String, modelId: String): Boolean
    external fun agentSessionPlan(requestJson: String): String?
    external fun webSearchStatePlan(requestJson: String): String?
    // Thinking display policy rules (chat-ui::thinking_display).
    external fun thinkingFromLegacyAutoCollapse(autoCollapse: Int): String?
    external fun thinkingEffectiveDuring(expand: Boolean, during: String): String
    external fun thinkingEffectiveAfter(expand: Boolean, after: String): String
    external fun thinkingExpandedByDefault(reasoningStreaming: Boolean, expand: Boolean, during: String, after: String): Boolean
    external fun resolveThinkingExpanded(override: Int, reasoningStreaming: Boolean, expand: Boolean, during: String, after: String): Boolean
    external fun shouldAnimateThinkingExpand(charCount: Int, contentHeightPx: Int, viewportHeightPx: Int): Boolean
    // Auto-compaction threshold math (chat-ui::context_compaction_thresholds).
    external fun contextCompactDefaultThresholdPercent(modelWindow: Int): Float
    external fun contextCompactThresholdPercent(modelWindow: Int, settingPercent: Int): Float
    external fun contextCompactThresholdTokensForSetting(modelWindow: Int, settingPercent: Int): Int
    external fun contextCompactThresholdTokensForPercent(modelWindow: Int, thresholdPercent: Float): Int
    external fun contextCompactReserveTokens(modelWindow: Int, settingPercent: Int): Int
    external fun contextCompactRecentTokenBudget(modelWindow: Int, requestWindow: Int, settingPercent: Int): Int
    // Rust-owned favorites observation state + derived views.
    external fun chatFavoritesNew(restoreJson: String?): Long
    external fun chatFavoritesFree(handle: Long)
    external fun chatFavoritesDispatch(handle: Long, eventJson: String): String?
    external fun chatFavoritesSnapshot(handle: Long): String?
    // Markdown soft-break normalization (chat-ui::markdown_soft_breaks).
    external fun markdownNormalizeSoftBreaks(markdown: String): String
    external fun markdownNeedsSoftBreak(line: String, next: String): Boolean
    external fun markdownFenceMarkerOf(trimmed: String): String?
    // List-item body indent clamp (chat-ui::markdown_list_indent).
    external fun markdownNormalizeListIndent(markdown: String): String
    // Typography effective value rules (chat-ui::typography_settings).
    external fun typographyEffectiveFontScale(overrideEnabled: Boolean, hasCustomScale: Boolean, customScale: Float, globalScale: Float): Float
    external fun typographyEffectiveTextColor(
        customColorEnabled: Boolean,
        slotIsUser: Boolean,
        useThemeColor: Boolean,
        isDark: Boolean,
        hasLight: Boolean,
        lightArgb: Int,
        hasDark: Boolean,
        darkArgb: Int,
        defaultArgb: Int,
        hasTheme: Boolean,
        themeArgb: Int,
    ): Int
    // Selection copy-text formatting (chat-ui::selection_copy_text); input is
    // already normalizeHtml'ed Markdown.
    external fun markdownSelectionCopyText(normalizedMarkdown: String): String
    // Message editing / inherited thinking (chat-ui::message_editing).
    external fun messageMarkInheritedThinking(text: String): String
    external fun messageEditableReasoning(reasoning: String, timelineJson: String): String?
    external fun messageInheritedThinking(assistant: Boolean, timelineJson: String, reasoning: String, reasoningSeconds: Long): String?
    external fun messageInheritedThinkingForEdit(assistant: Boolean, timelineJson: String, reasoning: String, reasoningSeconds: Long, hasEditedReasoning: Boolean, editedReasoning: String): String?
    external fun messageRewriteTimelineReasoning(timelineJson: String, reasoning: String): String?
    external fun messageRewriteTimelineText(timelineJson: String, text: String): String?
    // Attachment token estimation and outgoing-message eligibility.
    external fun attachmentTokenSummary(attachmentsJson: String): String?
    external fun messageIsSendableOutgoing(content: String, attachmentsJson: String): Boolean
    // User-message content JSON assembly (chat-ui::user_content).
    external fun userContentJson(text: String, attachmentsJson: String): String?
    // Generated-image follow-up rules (chat-ui::generated_image_reference).
    external fun generatedImageRecentId(pathJson: String, latestUserId: String, explicitReference: Boolean): String?
    external fun messageShouldAttachVisualFollowUp(roleUser: Boolean, id: String, hasLatestUser: Boolean, latestUserId: String, hasImageAttachment: Boolean, hasImage: Boolean): Boolean
    external fun generatedImageHeadContext(mentionsGeneratedImage: Boolean): String
    // Conversation title fallback / cleanup rules (chat-ui::conversation_title).
    external fun titleDerived(firstUserMessage: String, fallback: String): String
    external fun titleCleanGenerated(raw: String): String?
    external fun titleIsAuto(title: String): Boolean
    external fun titlePlan(requestJson: String): String?
    // Time/location reminder formatting (chat-ui::latest_reminder).
    external fun latestReminderNormalizeRegion(raw: String): String
    external fun latestReminderFormat(date: String, weekday: String, region: String, platform: String, languageLabel: String): String
    // Time-context tail note rules (chat-ui::time_context).
    external fun timeContextIsTrustworthy(millis: Long, nowMillis: Long): Boolean
    external fun timeContextSpanLabel(deltaMillis: Long, cjk: Boolean): String?
    external fun timeContextBuildNote(
        cjk: Boolean,
        nowMillis: Long,
        lastMessageAtMillis: Long,
        conversationStartMillis: Long,
        date: String,
        weekdayCjk: String,
        weekdayEn: String,
        timeHhmm: String,
        zoneId: String,
        offsetLabel: String,
        startDate: String,
        includeDate: Boolean,
        includeWeekday: Boolean,
    ): String
    external fun timeContextDateInstruction(date: String): String
    // API-key input cleanup / header safety (chat-ui::api_key).
    external fun apiKeyNormalize(raw: String): String
    external fun apiKeyIsHeaderSafe(key: String): Boolean
    external fun apiKeyFirstIllegalCode(key: String): Int
    // Image header sniffing / media-type guard / dimension limit (chat-ui::api_image).
    external fun apiImageExceedsDimensionLimit(width: Int, height: Int): Boolean
    external fun apiImageDetect(bytes: ByteArray): String
    external fun apiImageMediaTypeOf(bytes: ByteArray, declared: String): String
    external fun apiImageLegalMediaType(mime: String): String
    // Compaction checkpoint incremental fingerprint (chat-ui::compaction_checkpoint).
    external fun compactionFingerprint(partsJson: String): String
    // Backup import copy-title numbering + fresh-id remapping (chat-ui::backup_import).
    external fun backupUniqueCopyTitle(candidatesJson: String, takenJson: String): String?
    external fun backupFreshMessageRefs(newId: String, refsJson: String): String?
    external fun backupFreshCompactionRefs(newId: String, refsJson: String): String?

    // Rust-owned chat scroll follow intent (chat-ui::scroll_follow): detached
    // flag separating "user left the bottom" from mere scroll position.
    // Independent 18th handle registry; `scrollFollowFree` releases the handle.
    external fun scrollFollowNew(restoreJson: String?): Long
    external fun scrollFollowFree(handle: Long)
    external fun scrollFollowDispatch(handle: Long, eventJson: String): String?
    external fun scrollFollowSnapshot(handle: Long): String?

    // Rust-owned chat one-shot UI signals (chat-ui::chat_signals): composer
    // nudge / hide-keyboard / search-placement generations. Independent 19th
    // handle registry; `chatSignalsFree` releases the handle.
    external fun chatSignalsNew(restoreJson: String?): Long
    external fun chatSignalsFree(handle: Long)
    external fun chatSignalsDispatch(handle: Long, eventJson: String): String?
    external fun chatSignalsSnapshot(handle: Long): String?

    // Rust-owned Favorites dialog/sheet targets (chat-ui::favorites_overlays):
    // folder sheet mode, filter menu, new-folder/note/delete/viewer targets and
    // batch-delete confirmation. Independent 20th handle registry;
    // `favoriteOverlayFree` releases the handle.
    external fun favoriteOverlayNew(restoreJson: String?): Long
    external fun favoriteOverlayFree(handle: Long)
    external fun favoriteOverlayDispatch(handle: Long, eventJson: String): String?
    external fun favoriteOverlaySnapshot(handle: Long): String?

    // Rust-owned Favorites folder-sheet local state (chat-ui::favorite_folders_sheet):
    // provisional checked folder ids, inline create/rename/delete targets, name
    // error and closing latch. Independent 21st handle registry;
    // `favoriteFoldersSheetFree` releases the handle.
    external fun favoriteFoldersSheetNew(restoreJson: String?): Long
    external fun favoriteFoldersSheetFree(handle: Long)
    external fun favoriteFoldersSheetDispatch(handle: Long, eventJson: String): String?
    external fun favoriteFoldersSheetSnapshot(handle: Long): String?

    // Rust-owned chat image viewer / pending-attachment crop target
    // (chat-ui::chat_viewer): message image ordinal or pending image index +
    // allowCrop + crop index. Independent 22nd handle registry;
    // `chatViewerFree` releases the handle.
    external fun chatViewerNew(restoreJson: String?): Long
    external fun chatViewerFree(handle: Long)
    external fun chatViewerDispatch(handle: Long, eventJson: String): String?
    external fun chatViewerSnapshot(handle: Long): String?

    // Rust-owned conversation-switch transition state
    // (chat-ui::conversation_transition): switching/loading/showLoading flags
    // and previous conversation id. Independent 23rd handle registry;
    // `conversationTransitionFree` releases the handle.
    external fun conversationTransitionNew(restoreJson: String?): Long
    external fun conversationTransitionFree(handle: Long)
    external fun conversationTransitionDispatch(handle: Long, eventJson: String): String?
    external fun conversationTransitionSnapshot(handle: Long): String?

    // Rust-owned settings dialog target selection (chat-ui::settings_dialogs),
    // independent 24th handle registry; profiles/presets/share assets stay with
    // Compose and are resolved from the stored ids.
    external fun settingsDialogsNew(restoreJson: String?): Long
    external fun settingsDialogsFree(handle: Long)
    external fun settingsDialogsDispatch(handle: Long, eventJson: String): String?
    external fun settingsDialogsSnapshot(handle: Long): String?

    // Rust-owned root page-layer mount lifecycle (chat-ui::page_layers):
    // overlayShowing/overlayIsFavorites/settingsMounted/favoritesMounted.
    // Independent 25th handle registry; animations and Composition stay in Compose.
    external fun pageLayersNew(restoreJson: String?): Long
    external fun pageLayersFree(handle: Long)
    external fun pageLayersDispatch(handle: Long, eventJson: String): String?
    external fun pageLayersSnapshot(handle: Long): String?

    // Rust-owned WebDAV sync page sheet targets (chat-ui::sync_settings):
    // editing field (server/username/password/root) and clear-account confirm.
    // Independent 26th handle registry.
    external fun syncSettingsNew(restoreJson: String?): Long
    external fun syncSettingsFree(handle: Long)
    external fun syncSettingsDispatch(handle: Long, eventJson: String): String?
    external fun syncSettingsSnapshot(handle: Long): String?
    external fun syncPlan(requestJson: String): String?
    external fun davShardFileName(conversationId: String): String
    external fun davParseMultistatus(xml: String, basePath: String): String?
    external fun davRelativePath(href: String, basePath: String): String?
    external fun davNormalizePath(raw: String): String
    external fun davJoinPath(segmentsJson: String): String
    external fun davNormalizeEtag(raw: String): String?
    external fun davParseHttpDate(raw: String): Long
    external fun chatboxIndexResources(manifestJson: String): String
    external fun chatboxImageKeys(sessionJson: String): String
    external fun chatboxParseCopilots(manifestJson: String, now: Long): String
    external fun chatboxParseSession(sessionJson: String, now: Long): String?

    // Rust-owned settings overlay targets (chat-ui::settings_overlays):
    // custom theme editor / icon-restart confirmation. Independent 27th registry.
    external fun settingsOverlaysNew(restoreJson: String?): Long
    external fun settingsOverlaysFree(handle: Long)
    external fun settingsOverlaysDispatch(handle: Long, eventJson: String): String?
    external fun settingsOverlaysSnapshot(handle: Long): String?

    // Rust-owned API test / service-save feedback state
    // (chat-ui::settings_api_state): testing, testResult, profileError,
    // savingService. Independent 28th handle registry.
    external fun settingsApiStateNew(restoreJson: String?): Long
    external fun settingsApiStateFree(handle: Long)
    external fun settingsApiStateDispatch(handle: Long, eventJson: String): String?
    external fun settingsApiStateSnapshot(handle: Long): String?

    // Rust-owned loading-words add/edit/delete sheet targets
    // (chat-ui::loading_words_sheet). Independent 29th handle registry.
    external fun loadingWordsSheetNew(restoreJson: String?): Long
    external fun loadingWordsSheetFree(handle: Long)
    external fun loadingWordsSheetDispatch(handle: Long, eventJson: String): String?
    external fun loadingWordsSheetSnapshot(handle: Long): String?

    // Rust-owned onboarding async feedback (chat-ui::onboarding_feedback):
    // busy (key verification / import in flight) and error message.
    // Independent 30th handle registry.
    external fun onboardingFeedbackNew(restoreJson: String?): Long
    external fun onboardingFeedbackFree(handle: Long)
    external fun onboardingFeedbackDispatch(handle: Long, eventJson: String): String?
    external fun onboardingFeedbackSnapshot(handle: Long): String?

    // Rust-owned settings backup/import/export feedback
    // (chat-ui::settings_backup_state): message, importReading, archiveSaving.
    // Independent 31st handle registry.
    external fun settingsBackupStateNew(restoreJson: String?): Long
    external fun settingsBackupStateFree(handle: Long)
    external fun settingsBackupStateDispatch(handle: Long, eventJson: String): String?
    external fun settingsBackupStateSnapshot(handle: Long): String?

    // Rust-owned chat transient targets/feedback (chat-ui::chat_transients):
    // referencePickerOwner, exportHint, wallpaperEditorOpen. Independent 32nd registry.
    external fun chatTransientsNew(restoreJson: String?): Long
    external fun chatTransientsFree(handle: Long)
    external fun chatTransientsDispatch(handle: Long, eventJson: String): String?
    external fun chatTransientsSnapshot(handle: Long): String?

    // Rust-owned message share tools workflow state
    // (chat-ui::message_share_tools): busy, hint, preview, generatedWallpaper,
    // imageMode, hideBranding, personalizedChoice. Independent 33rd registry.
    external fun messageShareToolsNew(restoreJson: String?): Long
    external fun messageShareToolsFree(handle: Long)
    external fun messageShareToolsDispatch(handle: Long, eventJson: String): String?
    external fun messageShareToolsSnapshot(handle: Long): String?

    // Rust-owned service API page workflow state
    // (chat-ui::service_form_state): testing/testStatus, model/key dialogs,
    // error/errorAttempt, backInProgress. Independent 34th handle registry.
    external fun serviceFormStateNew(restoreJson: String?): Long
    external fun serviceFormStateFree(handle: Long)
    external fun serviceFormStateDispatch(handle: Long, eventJson: String): String?
    external fun serviceFormStateSnapshot(handle: Long): String?

    // Rust-owned custom theme editor navigation/preview state
    // (chat-ui::theme_editor_state): dark, mainTab, textPane, importSlot,
    // managing. Independent 35th handle registry.
    external fun themeEditorStateNew(restoreJson: String?): Long
    external fun themeEditorStateFree(handle: Long)
    external fun themeEditorStateDispatch(handle: Long, eventJson: String): String?
    external fun themeEditorStateSnapshot(handle: Long): String?

    // Rust-owned settings feedback/navigation marker
    // (chat-ui::settings_feedback_state): loadingWordsError, speechError,
    // deepLinkKey. Independent 36th handle registry.
    external fun settingsFeedbackStateNew(restoreJson: String?): Long
    external fun settingsFeedbackStateFree(handle: Long)
    external fun settingsFeedbackStateDispatch(handle: Long, eventJson: String): String?
    external fun settingsFeedbackStateSnapshot(handle: Long): String?

    // Rust-owned wallpaper editor save/remove/crop-reset state
    // (chat-ui::wallpaper_edit_state): removed, saving, imageAction.
    // Independent 37th handle registry.
    external fun wallpaperEditStateNew(restoreJson: String?): Long
    external fun wallpaperEditStateFree(handle: Long)
    external fun wallpaperEditStateDispatch(handle: Long, eventJson: String): String?
    external fun wallpaperEditStateSnapshot(handle: Long): String?

    // Rust-owned input-panel expansion/menu visibility
    // (chat-ui::input_panel_ui_state): legendExpanded, compactionMenuOpen,
    // promptPreviewExpanded, exportMenuOpen. Independent 38th handle registry.
    external fun inputPanelUiStateNew(restoreJson: String?): Long
    external fun inputPanelUiStateFree(handle: Long)
    external fun inputPanelUiStateDispatch(handle: Long, eventJson: String): String?
    external fun inputPanelUiStateSnapshot(handle: Long): String?

    // Rust-owned page-level open-row menu target
    // (chat-ui::row_menu_state): openTarget. Independent 39th handle registry.
    external fun rowMenuStateNew(restoreJson: String?): Long
    external fun rowMenuStateFree(handle: Long)
    external fun rowMenuStateDispatch(handle: Long, eventJson: String): String?
    external fun rowMenuStateSnapshot(handle: Long): String?

    // Stateless favorites-page view derivation (chat-ui::favorites_view): the
    // visible favorites set (search results → folder filter → sort) and the
    // conversation / folder display groups. No handle, no registry and no
    // retained state — one request JSON in, one response JSON out — so the
    // nine stateful registries above stay nine. An invalid request returns
    // null. The favorites rows, folders, memberships and rendering stay in
    // Kotlin; only ids cross the bridge.
    external fun favoritesView(requestJson: String): String?

    // Stateless chat-presentation derivations (chat-ui::chat_presentation):
    // share groups, multi-select delete expansion and the rendered message-row
    // list. No handle, no registry and no retained state — one request JSON in,
    // one response JSON out — so the nine stateful registries above stay nine.
    // An invalid request returns null. Message bodies stay in Kotlin; only ids,
    // indices and flags cross the bridge. `messageShareGroups`,
    // `deletionMessageIds` and `messageListEntries` remain the public Kotlin
    // entry points (see ChatPresentation.kt).
    external fun chatShareGroups(requestJson: String): String?
    external fun chatDeletionMessageIds(requestJson: String): String?
    external fun chatMessageListEntries(requestJson: String): String?

    // Stateless message-index entry derivation (chat-ui::message_index): USER
    // filtering, deletedNavigation exclusion, favourite attribution, ordering
    // and preview text in one pure Rust call. No handle, no registry and no
    // retained state — one request JSON in, one response JSON out — so the nine
    // stateful registries above stay nine. `messages` carries ids, roles, full
    // bodies and attachment `isImage`/`name` only (attachment data never
    // crosses); `favoriteIds` is set membership; `labels` carries the localized
    // strings resolved in Kotlin (`empty`/`image` final, `attachments`/`file`
    // templates with `{count}`/`{name}`). An invalid request returns null.
    // There is no Kotlin fallback; see MessageIndexModel.kt.
    external fun messageIndexEntries(requestJson: String): String?

    // Stateless history-drawer time grouping (chat-ui::history_groups): pinned
    // conversations first, then TODAY / YESTERDAY / LAST_7_DAYS / EARLIER by
    // how long ago each non-pinned conversation was updated. No handle, no
    // registry and no retained state — one request JSON in, one response JSON
    // out — so the nine stateful registries above stay nine. An invalid request
    // returns null. Only ids, pinned flags and updatedAt timestamps cross the
    // bridge; the conversations and their rendering stay in Kotlin.
    external fun historyGroups(requestJson: String): String?

    // Stateless share-export derivations (chat-ui::share_export): the share
    // file name, the clipboard plain text and the exported Markdown document.
    // No handle, no registry and no retained state — one pure call in and the
    // complete result out — so the nine stateful registries above stay nine.
    // `sharePlainText` / `shareMarkdown` take one request JSON and return the
    // export text itself (not JSON); an invalid request returns null.
    // `shareFileName` takes the title as a raw Java string and returns the
    // sanitized name as raw UTF-16 units, so a `take(70)` cut may leave a lone
    // high surrogate exactly like the old Kotlin. These derivations have no
    // Kotlin fallback; see ShareExport.kt.
    external fun shareFileName(title: String): String?
    external fun sharePlainText(requestJson: String): String?
    external fun shareMarkdown(requestJson: String): String?
    external fun shareRenderPlan(requestJson: String): String?
    external fun replyTimelinePlan(requestJson: String): String?
    external fun textLayoutPlan(requestJson: String): String?
    external fun imageIntentPlan(requestJson: String): String?
    // Image model normalization / native adapter / image URL rules (chat-ui::image_route).
    external fun normalizedGeminiModel(model: String): String
    external fun usesGeminiInteractions(model: String): Boolean
    external fun nativeImageAdapter(
        nativeResponsesEnabled: Boolean,
        imageGenerationEnabled: Boolean,
        model: String,
        resolvedApiStyle: String,
    ): String?
    external fun imagePreviewAspectRatio(adapter: String, size: String, aspectRatio: String): Float
    external fun imageConnectionBase(chatBaseUrl: String, configuredBaseUrl: String, reuseChatKey: Boolean): String?
    external fun imageResponse(adapter: String, body: String): Array<Any?>?
    external fun imageHttpError(body: String): String?
    external fun imageRequestPlan(requestJson: String): String?
    external fun imageModelListingPlan(adapter: String, base: String): String?
    external fun modelCatalogParse(raw: String): String
    external fun textChunksNew(maxChars: Int): Long
    external fun textChunksCall(handle: Long, text: String): String?
    external fun textChunksFree(handle: Long)

    // Rust-owned streaming reply accumulator
    // (chat-ui::reply_accumulator::ReplyAccumulatorState): response-scoped
    // block index map, pending Text/Thinking accumulation, citation url
    // dedupe, signature deltas, title/stopReason and thinking timing. This is
    // the tenth stateful UI registry (after shell, composer_ui, selection,
    // share_selection, history_search, favorites_ui, settings_nav, onboarding
    // and chat_selection); ids are scoped to the reply-accumulator registry
    // and never alias the other nine. `replyAccumulatorFree` releases the
    // handle. `replyAccumulatorConsume` / `Seed` / `Settle` return false for a
    // dead handle or malformed JSON and leave the state untouched;
    // `replyAccumulatorThinkingMillis` returns JSON `null` (no contributing
    // thinking block) or a millisecond number, and Java null for a dead
    // handle. Block JSON is the existing `ReplyBlocks` serialization dialect.
    external fun replyAccumulatorNew(restoreJson: String?): Long
    external fun replyAccumulatorFree(handle: Long)
    external fun replyAccumulatorConsume(handle: Long, eventJson: String, now: Long): Boolean
    external fun replyAccumulatorSeed(handle: Long, blocksJson: String): Boolean
    external fun replyAccumulatorSettle(handle: Long, now: Long): Boolean
    external fun replyAccumulatorSnapshot(handle: Long): String?
    external fun replyAccumulatorThinkingMillis(handle: Long, now: Long): String?
}
