package app.ironlog.data.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.StopReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val HTTP_TOO_MANY = 429
private const val HTTP_SERVER = 500

/** The SDK would describe the phone's system in these; nobody needs that here. */
private val SYSTEM_HEADERS = listOf("X-Stainless-OS", "X-Stainless-OS-Version", "X-Stainless-Arch", "X-Stainless-Runtime-Version")

/**
 * One request to the Claude API with the user's own key, with every failure turned into an [AiReply]. [what] = "review",
 * "estimate": for the messages. [retry] = what the user can do about a busy or unreachable service.
 */
internal suspend fun askClaude(apiKey: String, what: String, retry: String, params: MessageCreateParams, baseUrl: String? = null): AiReply =
    withContext(Dispatchers.IO) {
        val client: AnthropicClient = AnthropicOkHttpClient.builder().apiKey(apiKey).apply {
            baseUrl?.let { baseUrl(it) }
            SYSTEM_HEADERS.forEach { putHeader(it, "unknown") }
        }.build()
        try {
            val response = client.messages().create(params)
            val text = response.content().flatMap { block -> block.text().map { listOf(it.text()) }.orElse(emptyList()) }
                .joinToString("\n").trim()
            when {
                response.stopReason().orElse(null) == StopReason.REFUSAL -> AiReply.Failed("Claude declined to write this $what.")
                text.isEmpty() -> AiReply.Failed("Claude returned an empty $what.")
                else -> AiReply.Text(text, response.model().asString())
            }
        } catch (e: UnauthorizedException) {
            AiReply.BadKey("The API key was rejected (${e.statusCode()}). Check it in Settings → Claude (AI).")
        } catch (e: PermissionDeniedException) {
            AiReply.BadKey("The API key can't use this model (${e.statusCode()}).")
        } catch (e: AnthropicServiceException) {
            val code = e.statusCode()
            if (code == HTTP_TOO_MANY || code >= HTTP_SERVER) {
                AiReply.Transient("Claude is busy ($code). $retry")
            } else {
                AiReply.Failed("Request failed ($code): ${e.apiMessage().orElse(e.message ?: "")}")
            }
        } catch (e: AnthropicIoException) {
            AiReply.Transient("No connection to the Claude API. $retry")
        } finally {
            client.close()
        }
    }
