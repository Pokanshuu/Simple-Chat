package com.simplechat.app.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.simplechat.app.R
import com.simplechat.app.data.Attachment
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.db.FavoriteMembershipEntity
import com.simplechat.app.db.MessageDeletionScope
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.favorites.FavoriteFoldersSheet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * `ChatScreen.kt` 末尾的 overlay / dialog 宿主（AI 回复编辑、图片查看与裁剪、
 * 删除确认与收藏夹面板）。
 *
 * 这些块原先直接内联在 `ChatScreen` 主体末尾，只依赖少量局部值（`vm`、
 * `chatOverlay` / `chatViewer` / `chatSelection` / `shareSelection` 控制器、待发
 * 附件与裁剪位图）。抽出后每个宿主只声明自己真正需要的 controller、状态与
 * 回调，读取 controller 快照的位置收进各自的重组范围，弹窗内容与顺序保持
 * 逐行一致。
 */

/** 当前打开的 AI 回复编辑器；底部按钮选择保存或修改并续写。 */
internal data class AiEditRequest(val target: UiMessage)

/**
 * AI 回复编辑弹窗宿主：`chatOverlay` 的目标 id 在 `ChatScreen` 中解析成
 * [AiEditRequest]，这里渲染 [AiEditDialog]；保存走 `vm.editMessage(resend=false)`，
 * 「修改并续写」交给调用方的 `requestResend`（包含"恢复跟随"的副作用）。
 */
@Composable
internal fun ChatAiEditHost(
    vm: ChatViewModel,
    chatOverlay: ChatOverlayController,
    aiEditTarget: AiEditRequest?,
    requestResend: (target: UiMessage, text: String, attachments: List<Attachment>, editedReasoning: String?) -> Unit,
) {
    // ── AI 回复编辑：同一张卡片由底部按钮选择保存或续写 ───────────

    aiEditTarget?.let { request ->
        val target = request.target
        AiEditDialog(
            initial = target.content,
            initialReasoning = editableReasoningOf(target),
            onDismiss = { chatOverlay.hideAiEdit() },
            onSave = { text, editedReasoning ->
                chatOverlay.hideAiEdit()
                vm.editMessage(target, text, resend = false, editedReasoning = editedReasoning)
            },
            onContinue = { text, editedReasoning ->
                chatOverlay.hideAiEdit()
                requestResend(target, text, target.attachments, editedReasoning)
            },
        )
    }
}

/**
 * 图片查看器 + 待发送附件裁剪的宿主。
 *
 * 查看器只存目标（纯 Kotlin `ChatViewerMachine`）；图片列表 / 选中项按实时消息或
 * 待发列表解析。裁剪确认后的 `pending` 更新与 `cropBitmap` 仍由 `ChatScreen` 的
 * Compose 状态持有，这里经回调写回；`scope` 用调用方的 `rememberCoroutineScope()`，
 * 保证图片解码/裁剪协程的取消范围与抽出前一致。
 */
@Composable
internal fun ChatAttachmentViewerHost(
    vm: ChatViewModel,
    chatViewer: ChatViewerController,
    pending: List<Attachment>,
    onPendingChange: (List<Attachment>) -> Unit,
    referenceImages: Map<String, List<Attachment>>,
    imageMode: Boolean,
    composerKey: String,
    cropBitmap: android.graphics.Bitmap?,
    onCropBitmapChange: (android.graphics.Bitmap?) -> Unit,
    scope: CoroutineScope,
) {
    val context = LocalContext.current
    // ── 图片放大查看 ──────────────────────────────────────

    // 查看器只存目标（纯 Kotlin `ChatViewerMachine`）；图片列表/选中项按实时消息或待发列表解析。
    val viewerTarget = chatViewer.viewer
    if (viewerTarget != null) {
        when (viewerTarget.source) {
            "message" -> {
                val targetId = viewerTarget.messageId
                val ordinal = viewerTarget.imageOrdinal
                val targetImages = targetId
                    ?.let { id -> vm.messages.firstOrNull { it.id == id } }
                    ?.attachments?.filter { it.isImage }.orEmpty()
                val initial = ordinal?.let { targetImages.getOrNull(it) }
                if (initial != null) {
                    val allImages = vm.messages.flatMap { item -> item.attachments.filter { it.isImage } }
                    val initialIndex = allImages.indexOf(initial).coerceAtLeast(0)
                    AttachmentViewerDialog(
                        images = allImages,
                        initial = initial,
                        initialIndex = initialIndex,
                        onDismiss = { chatViewer.dismissViewer() },
                    )
                } else {
                    LaunchedEffect(viewerTarget) { chatViewer.dismissViewer() }
                }
            }
            "pending" -> {
                val imageList = (if (imageMode) referenceImages[composerKey].orEmpty() else pending)
                    .filter { it.isImage }
                val pendingIndex = viewerTarget.imageIndex
                val initial = pendingIndex?.let { imageList.getOrNull(it) }
                if (pendingIndex != null && initial != null) {
                    AttachmentViewerDialog(
                        images = imageList,
                        initial = initial,
                        initialIndex = pendingIndex,
                        onDismiss = { chatViewer.dismissViewer() },
                        onCrop = if (viewerTarget.allowCrop) {
                            { target ->
                                chatViewer.beginCrop()
                                scope.launch {
                                    val bitmap = com.simplechat.app.data.AttachmentImport.decodeImage(context, target)
                                    if (bitmap != null) {
                                        if (chatViewer.cropIndex == pendingIndex) onCropBitmapChange(bitmap)
                                    } else {
                                        chatViewer.finishCrop()
                                    }
                                }
                            }
                        } else null,
                    )
                } else {
                    LaunchedEffect(viewerTarget, imageList.size) { chatViewer.dismissViewer() }
                }
            }
            else -> LaunchedEffect(viewerTarget) { chatViewer.dismissViewer() }
        }
    }

    // ── 待发送附件裁剪（通用裁剪器，docs/32 §32.6.5）──────────────

    val cropIndex = chatViewer.cropIndex
    if (cropIndex != null) {
        val pendingImages = pending.filter { it.isImage }
        val cropTarget = pendingImages.getOrNull(cropIndex)
        val bitmap = cropBitmap
        if (cropTarget != null && bitmap != null) {
            val image = remember(bitmap) { bitmap.asImageBitmap() }
            com.simplechat.app.ui.common.ImageCropper(
                image = image,
                aspects = com.simplechat.app.ui.common.attachmentCropAspects(),
                onDismiss = {
                    onCropBitmapChange(null)
                    chatViewer.finishCrop()
                },
                onConfirm = { rect ->
                    val target = cropTarget
                    onCropBitmapChange(null)
                    chatViewer.finishCrop()
                    scope.launch {
                        val updated = com.simplechat.app.data.AttachmentImport.crop(
                            bitmap,
                            target,
                            android.graphics.Rect(Math.round(rect.left), Math.round(rect.top), Math.round(rect.right), Math.round(rect.bottom)),
                        )
                        onPendingChange(pending.map { if (it === target) updated else it })
                    }
                },
            )
        } else if (cropTarget == null) {
            LaunchedEffect(cropIndex, pending.size) {
                onCropBitmapChange(null)
                chatViewer.finishCrop()
            }
        }
    }
}

/**
 * 删除单条确认 / 多选删除确认 / 收藏夹面板三个弹窗的宿主。
 *
 * 目标消息仍由 `chatOverlay` 快照里的 id 从 `vm.messages` 解析；多选删除仍经
 * [deletionMessageIds] 按"轮"展开（纯函数有单测）；删除后的列表锚点由调用方传入的
 * `onAnchorVisibleRows` 负责（它操作 `PathScrollController` 与跟随状态，留在
 * `ChatScreen` 内）。收藏夹面板的文件夹 / 成员映射由调用方以当前快照传入。
 */
@Composable
internal fun ChatDeleteAndFavoriteHost(
    vm: ChatViewModel,
    chatOverlay: ChatOverlayController,
    chatSelection: ChatSelectionController,
    shareSelection: MessageShareSelection,
    shareGroups: List<MessageShareGroup>,
    visibleShareMessages: List<UiMessage>,
    canDeleteMessages: Boolean,
    favoriteIdByMessage: Map<String, String>,
    favoriteFolders: List<FavoriteFolderEntity>,
    favoriteMemberships: List<FavoriteMembershipEntity>,
    onAnchorVisibleRows: () -> Unit,
) {
    val deleteTarget = chatOverlay.deleteMessageId?.let { id -> vm.messages.firstOrNull { it.id == id } }
    // ── 删除单条确认 ──────────────────────────────────────

    deleteTarget?.takeIf { canDeleteMessages }?.let { target ->
        AppConfirmDialog(
            title = stringResource(R.string.msg_delete_title),
            message = if (target.role == MessageRole.ASSISTANT) {
                stringResource(R.string.msg_delete_reply_body, stringResource(R.string.msg_delete_body))
            } else {
                stringResource(R.string.msg_delete_body)
            },
            confirmText = stringResource(R.string.msg_delete_current_version),
            secondaryText = stringResource(R.string.msg_delete_all_versions),
            tertiaryText = stringResource(R.string.msg_delete_current_and_following),
            destructive = true,
            onDismiss = { chatOverlay.hideDelete() },
            onConfirm = {
                chatOverlay.hideDelete()
                vm.deleteMessage(target, MessageDeletionScope.CURRENT_KEEP_BRANCHES) {
                    onAnchorVisibleRows()
                }
            },
            onSecondary = {
                chatOverlay.hideDelete()
                vm.deleteMessage(target, MessageDeletionScope.ALL_VERSIONS) {
                    onAnchorVisibleRows()
                }
            },
            onTertiary = {
                chatOverlay.hideDelete()
                vm.deleteMessage(target, MessageDeletionScope.CURRENT_AND_DESCENDANTS) {
                    onAnchorVisibleRows()
                }
            },
        )
    }

    val pendingDeleteGroups = if (chatOverlay.pendingDeleteGroups) shareSelection.selected(shareGroups) else null
    pendingDeleteGroups?.takeIf { canDeleteMessages && it.isNotEmpty() }?.let { selectedGroups ->
        /*
         * 多选删除的勾选粒度是**单条消息**，但真正删除时要按"轮"展开：
         * 只删用户消息会留下一条没有提问的 AI 回复（实测 bug：删除后那条回复
         * 还挂在时间线上，后续消息的角色交替也乱了）。展开规则见
         * [deletionMessageIds]，纯函数有单测。
         */
        val selectedIds = remember(selectedGroups) {
            selectedGroups.flatMap { group -> group.messages.map { it.id } }.toSet()
        }
        val deletionIds = remember(selectedIds, visibleShareMessages) {
            deletionMessageIds(visibleShareMessages, selectedIds)
        }
        AppConfirmDialog(
            title = stringResource(R.string.share_delete_title),
            message = stringResource(R.string.share_delete_warning, deletionIds.size),
            confirmText = stringResource(R.string.share_delete_confirm),
            destructive = true,
            onDismiss = { chatOverlay.hidePendingDeleteGroups() },
            onConfirm = {
                val messageIds = deletionIds.toList()
                chatOverlay.hidePendingDeleteGroups()
                shareSelection.close()
                chatSelection.setDeleteSelectionMode(false)
                vm.deleteSelectedVersions(messageIds) {
                    onAnchorVisibleRows()
                }
            },
        )
    }
    val favoriteSheetMessage = chatOverlay.favoriteSheetMessageId?.let { id -> vm.messages.firstOrNull { it.id == id } }
    favoriteSheetMessage?.let { message ->
        val favoriteId = favoriteIdByMessage[message.id]
        val selectedFolders = favoriteMemberships
            .filter { it.favoriteId == favoriteId }
            .map { it.folderId }
        FavoriteFoldersSheet(
            folders = favoriteFolders,
            counts = favoriteMemberships.groupingBy { it.folderId }.eachCount(),
            selected = selectedFolders,
            confirmText = stringResource(R.string.action_save),
            onDismiss = { chatOverlay.hideFavoriteSheet() },
            onApply = { folderIds ->
                vm.setFavoriteFolders(message.id, folderIds)
                chatOverlay.hideFavoriteSheet()
            },
            // 与收藏页同一个面板：标题行右侧「新建收藏夹」，失败（重名/空/上限）由面板内提示
            onCreate = { name, done -> vm.createFavoriteFolder(name, done) },
        )
    }
}
