package com.replyassist.generation

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.replyassist.reply.ReplyService
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelSettingsTest {
    @Test
    fun legacySelectionBecomesTwoIndependentSelections() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedName = "model-settings-test-${UUID.randomUUID()}"
        val isolated = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String?, mode: Int) =
                context.getSharedPreferences(isolatedName, mode)
        }
        try {
            val preferences = isolated.getSharedPreferences(isolatedName, Context.MODE_PRIVATE)
            check(preferences.edit().putString("active_service", "QWEN").putString("model_QWEN", "qwen-previous").commit())
            val settings = ModelSettings(isolated)
            val flash = ModelSelection(ReplyService.QWEN, QWEN_FLASH_CHARACTER, DEFAULT_QWEN_URL)
            val plus = flash.copy(model = QWEN_PLUS_CHARACTER)
            assertEquals("qwen-previous", settings.active(ModelUse.ADVICE).model)
            assertEquals("qwen-previous", settings.active(ModelUse.DRAFT).model)
            settings.save(flash, ModelUse.ADVICE)
            assertEquals("qwen-previous", settings.active(ModelUse.DRAFT).model)
            settings.save(plus, ModelUse.DRAFT)
            settings.save(plus.copy(model = "qwen-test-default"), use = null)
            val reopened = ModelSettings(isolated)
            assertEquals(flash, reopened.active(ModelUse.ADVICE))
            assertEquals(plus, reopened.active(ModelUse.DRAFT))
        } finally {
            context.deleteSharedPreferences(isolatedName)
        }
    }

    @Test
    fun stewardRedactsTheEntireWorkspaceCredential() {
        val secret = listOf("sk", "ws", "SYNTHETIC_WORKSPACE_0123456789").joinToString("-")
        val text = redactCredentials("配置时填了 $secret")
        assertEquals("配置时填了 [密钥已隐藏]", text)
        assertFalse(text.contains("WORKSPACE"))
    }
}
