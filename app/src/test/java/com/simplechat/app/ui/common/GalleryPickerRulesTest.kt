package com.simplechat.app.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryPickerRulesTest {
    @Test
    fun `vendor gallery is only attempted when original contract falls back to document picker for images`() {
        assertTrue(shouldTryVendorGallery("android.intent.action.OPEN_DOCUMENT", imageOnly = true))
    }

    @Test
    fun `system and OEM photo pickers keep their original intent`() {
        val pickerActions = listOf(
            "android.provider.action.PICK_IMAGES",
            "com.google.android.gms.provider.action.PICK_IMAGES",
            "androidx.activity.result.contract.action.PICK_IMAGES",
        )
        pickerActions.forEach { action ->
            assertFalse("photo picker must not be replaced: $action", shouldTryVendorGallery(action, imageOnly = true))
        }
    }

    @Test
    fun `video and mixed media keep the original document fallback`() {
        assertFalse(shouldTryVendorGallery("android.intent.action.OPEN_DOCUMENT", imageOnly = false))
    }

    @Test
    fun `unknown or missing action never opts into vendor gallery`() {
        assertFalse(shouldTryVendorGallery(null, imageOnly = true))
        assertFalse(shouldTryVendorGallery("", imageOnly = true))
        assertFalse(shouldTryVendorGallery("android.media.action.IMAGE_CAPTURE", imageOnly = true))
    }

    @Test
    fun `explicit attachment limit truncates oversized vendor result`() {
        val picked = (1..6).map { "content://gallery/image-$it" }
        assertEquals(picked.take(3), limitPickedMedia(picked, 3))
    }

    @Test
    fun `smaller result and cancellation stay intact`() {
        assertEquals(listOf("content://gallery/only"), limitPickedMedia(listOf("content://gallery/only"), 3))
        assertEquals(emptyList<String>(), limitPickedMedia(emptyList<String>(), 3))
    }

    @Test
    fun `default contract does not silently add a fixed cap`() {
        val picked = (1..150).map { "content://gallery/image-$it" }
        assertEquals(picked, limitPickedMedia(picked, null))
    }
}
