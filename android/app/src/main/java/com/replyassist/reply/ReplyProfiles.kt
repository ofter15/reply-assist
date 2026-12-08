package com.replyassist.reply

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class PersonalProfile(val facts: String = "", val style: String = "") {
    fun fields() = linkedMapOf("facts" to facts, "style" to style)
}

data class ContactProfile(
    val relationship: String = "",
    val memories: String = "",
    val style: String = "",
    val examples: String = "",
    val strategy: String = "",
) {
    fun fields() = linkedMapOf(
        "relationship" to relationship, "memories" to memories, "style" to style,
        "examples" to examples, "strategy" to strategy,
    )
}

internal val profileLabels = mapOf(
    "facts" to "可聊的个人信息", "style" to "说话习惯", "relationship" to "现在的关系与边界",
    "goal" to "想往哪发展", "memories" to "共同记忆", "examples" to "真实回复示例", "strategy" to "相处偏好",
)

internal const val PROFILE_FIELD_LIMIT = 4_000
internal const val PERSONAL_SCOPE = "personal"
internal fun encodeProfile(fields: Map<String, String>): String = JsonObject(
    fields.filterValues { it.isNotBlank() }.mapValues { JsonPrimitive(it.value.trim()) },
).takeIf { it.isNotEmpty() }?.toString().orEmpty()

internal fun readPersonalProfile(value: String): PersonalProfile {
    val fields = parseProfile(value)
    return PersonalProfile(fields.text("facts"), fields.text("style"))
}

internal fun readContactProfile(value: String): ContactProfile {
    val fields = parseProfile(value)
    return ContactProfile(
        fields.text("relationship"), fields.text("memories"), fields.text("style"), fields.text("examples"), fields.text("strategy"),
    )
}

internal fun profileJson(fields: Map<String, String>): JsonObject? =
    encodeProfile(fields).takeIf(String::isNotEmpty)?.let(::parseProfile)

private fun parseProfile(value: String): JsonObject =
    if (value.isEmpty()) JsonObject(emptyMap()) else Json.decodeFromString<JsonObject>(value)

private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.content.orEmpty()
