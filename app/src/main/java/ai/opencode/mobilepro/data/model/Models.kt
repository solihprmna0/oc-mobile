package ai.opencode.mobilepro.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
data class ServerProfile(
    val id: String,
    val name: String,
    val url: String,
    val username: String = "opencode",
    val password: String = "",
    val alternateUrls: List<String> = emptyList(),
    val isV2: Boolean? = null,
    val lastConnectedAt: Long = 0L
)

@Serializable
data class SessionInfo(
    val id: String,
    val title: String = "",
    val parentID: String? = null,
    val directory: String? = null,
    val timeCreated: Long = 0L,
    val timeUpdated: Long = 0L,
    val archived: Boolean = false,
    val cost: Double = 0.0,
    val tokensInput: Long = 0L,
    val tokensOutput: Long = 0L,
    val tokensReasoning: Long = 0L
)

@Serializable
data class ChatMessage(
    val id: String,
    val sessionID: String,
    val role: String,
    val text: String = "",
    val timeCreated: Long = 0L,
    val agent: String? = null,
    val modelID: String? = null,
    val providerID: String? = null
)

@Serializable
data class MessagePart(
    val id: String,
    val messageID: String = "",
    val type: String,
    val text: String? = null,
    val tool: String? = null,
    val callID: String? = null,
    val state: String? = null,
    val input: String? = null,
    val output: String? = null,
    val title: String? = null
)

@Serializable
data class AgentInfo(
    val name: String,
    val description: String? = null,
    val mode: String? = null,
    val builtIn: Boolean = true
)

@Serializable
data class ModelInfo(
    val providerID: String,
    val id: String,
    val name: String? = null,
    val contextLimit: Long = 0L
)

@Serializable
data class ProviderInfo(
    val id: String,
    val name: String? = null,
    val models: List<ModelInfo> = emptyList()
)

@Serializable
data class PermissionRequestInfo(
    val id: String,
    val sessionID: String,
    val permission: String = "",
    val patterns: List<String> = emptyList(),
    val metadata: String = "",
    val always: List<String> = emptyList(),
    val toolMessageID: String? = null
)

@Serializable
data class FileEntry(
    val name: String,
    val path: String,
    val type: String,
    val size: Long = 0L
)

@Serializable
data class UsageStats(
    val totalInputTokens: Long,
    val totalOutputTokens: Long,
    val totalCost: Double,
    val perModel: Map<String, Long>,
    val perDayInput: Map<String, Long>,
    val perDayOutput: Map<String, Long>
)

data class SseEvent(
    val type: String,
    val sessionID: String?,
    val messageID: String?,
    val part: MessagePart?,
    val text: String?,
    val raw: JsonObject
)

val AppJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}