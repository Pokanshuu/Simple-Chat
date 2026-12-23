package com.simplechat.app.ui.common

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts

/**
 * 系统没有可用的 Photo Picker（含 Google/OEM 扩展）时，AndroidX 原契约会退回 SAF 文件管理器。
 * 部分国内厂商（OPPO、小米、华为等）的相册只实现标准的 `ACTION_PICK` + 图片通配 MIME，没有实现
 * Photo Picker；这时先用厂商相册网格，解析不到仍退回原契约生成的 `OPEN_DOCUMENT`。
 *
 * 只包一层契约，不改 AndroidX 库、不硬编码厂商 Activity。createIntent 先问原契约，确保
 * Android 13+、Android 11/12 + Photo Picker 扩展、OEM fallback Photo Picker 的 intent 原样透传。
 * 结果交给原契约解析：它同时支持单选 `data`、多选 `ClipData`，以及 action 为空的返回 intent。
 */
class VendorAwarePickVisualMedia :
    ActivityResultContract<PickVisualMediaRequest, Uri?>() {
    private val delegate = ActivityResultContracts.PickVisualMedia()

    override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent {
        val original = delegate.createIntent(context, input)
        if (!shouldTryVendorGallery(
                original.action,
                imageOnly = input.mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly,
            )
        ) {
            return original
        }
        return resolveVendorGallery(context) ?: original
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        delegate.parseResult(resultCode, intent)
}

/**
 * 图片多选的厂商相册回退；单选、取消、上限截断和多选结果读取与 [VendorAwarePickVisualMedia] 同一套策略。
 *
 * [maxItems] 为 null 时不额外设上限：AndroidX 的默认上限随系统 Photo Picker 能力变化，
 * 旧系统 SAF 回退本身也不设上限，不能在包装层偷换成固定 100 张。传了明确上限（如参考图 3 张）时，
 * 即使厂商相册忽略 `EXTRA_ALLOW_MULTIPLE` / 选择上限，解析结果也只取前 [maxItems] 个。
 */
class VendorAwarePickMultipleVisualMedia(
    maxItems: Int? = null,
) : ActivityResultContract<PickVisualMediaRequest, List<Uri>>() {
    private val requestedMaxItems: Int? = maxItems
    private val delegate = if (maxItems == null) {
        ActivityResultContracts.PickMultipleVisualMedia()
    } else {
        ActivityResultContracts.PickMultipleVisualMedia(maxItems)
    }

    override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent {
        val original = delegate.createIntent(context, input)
        if (!shouldTryVendorGallery(
                original.action,
                imageOnly = input.mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly,
            )
        ) {
            return original
        }
        val vendor = resolveVendorGallery(context) ?: return original
        return vendor.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> {
        val picked = delegate.parseResult(resultCode, intent)
        return limitPickedMedia(picked, requestedMaxItems)
    }
}

/** 用标准隐式 intent 交给系统解析；匹配不到默认处理者时返回 null，由调用方回退原契约。 */
private fun resolveVendorGallery(context: Context): Intent? {
    val intent = Intent(Intent.ACTION_PICK).apply { setType(GALLERY_IMAGE_MIME) }
    val resolved = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
    return if (resolved != null) intent else null
}

private const val GALLERY_IMAGE_MIME = "image/*"
