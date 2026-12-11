package com.inknotes.app.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.ContentTooLargeException
import com.anthropic.errors.InternalServerException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.ServiceUnavailableException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaBase64PdfSource
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaImageBlockParam
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaRequestDocumentBlock
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.MessageCreateParams
import java.time.Duration
import java.util.Base64

/**
 * Talks to Claude for the study tools, with the student's own API key.
 *
 * Every request asks for JSON in a given shape (structured outputs), so callers get parseable
 * text back. Refusals from Claude's safety checks are retried on a suitable fallback model by the
 * API (server-side fallbacks); if the answer is still a refusal it is reported as such.
 *
 * Blocking: call from a background thread.
 */
class ClaudeClient(apiKey: String) : AutoCloseable {

    /** One piece of what is sent: text, a JPEG page picture, or a PDF. */
    sealed class Part {
        class Text(val text: String) : Part()
        class Jpeg(val bytes: ByteArray) : Part()
        class Pdf(val bytes: ByteArray, val title: String) : Part()
    }

    /** Why a request failed, in terms the app can explain to the student. */
    class AiException(val kind: Kind, message: String? = null, cause: Throwable? = null) : Exception(message ?: kind.name, cause) {
        enum class Kind { BAD_KEY, NO_ACCESS, RATE_LIMIT, BUSY, NETWORK, TOO_LARGE, REFUSED, CUT_OFF, OTHER }
    }

    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .timeout(Duration.ofMinutes(5))
        .maxRetries(2)
        .build()

    /**
     * Send [parts] (in order) as one user message with [system] instructions and get back the JSON
     * text that matches [schema].
     */
    fun json(system: String, parts: List<Part>, schema: Map<String, Any>, effort: BetaOutputConfig.Effort = BetaOutputConfig.Effort.MEDIUM): String {
        val format = BetaJsonOutputFormat.builder()
            .schema(
                BetaJsonOutputFormat.Schema.builder()
                    .putAllAdditionalProperties(schema.mapValues { JsonValue.from(it.value) })
                    .build(),
            )
            .build()
        val params = MessageCreateParams.builder()
            .model(MODEL)
            .maxTokens(MAX_TOKENS)
            .system(system)
            .outputConfig(BetaOutputConfig.builder().effort(effort).format(format).build())
            .fallbacksDefault()
            .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
            .addUserMessageOfContentBlockParams(parts.map(::block))
            .build()

        val response = try {
            client.beta().messages().create(params)
        } catch (e: UnauthorizedException) {
            throw AiException(AiException.Kind.BAD_KEY, cause = e)
        } catch (e: PermissionDeniedException) {
            throw AiException(AiException.Kind.NO_ACCESS, cause = e)
        } catch (e: RateLimitException) {
            throw AiException(AiException.Kind.RATE_LIMIT, cause = e)
        } catch (e: ContentTooLargeException) {
            throw AiException(AiException.Kind.TOO_LARGE, cause = e)
        } catch (e: OverloadedException) {
            throw AiException(AiException.Kind.BUSY, cause = e)
        } catch (e: ServiceUnavailableException) {
            throw AiException(AiException.Kind.BUSY, cause = e)
        } catch (e: InternalServerException) {
            throw AiException(AiException.Kind.BUSY, cause = e)
        } catch (e: BadRequestException) {
            // A request that is too big (too many pages / too long a PDF) comes back as a 400.
            val msg = e.message.orEmpty()
            val tooBig = msg.contains("too long", true) || msg.contains("too large", true) || msg.contains("maximum", true)
            throw AiException(if (tooBig) AiException.Kind.TOO_LARGE else AiException.Kind.OTHER, msg, e)
        } catch (e: AnthropicServiceException) {
            throw AiException(AiException.Kind.OTHER, e.message, e)
        } catch (e: AnthropicIoException) {
            throw AiException(AiException.Kind.NETWORK, cause = e)
        }

        val stop = response.stopReason().orElse(null)
        if (stop == BetaStopReason.REFUSAL) {
            val why = response.stopDetails().flatMap { it.explanation() }.orElse(null)
            throw AiException(AiException.Kind.REFUSED, why)
        }
        if (stop == BetaStopReason.MAX_TOKENS) throw AiException(AiException.Kind.CUT_OFF)
        val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("")
        if (text.isBlank()) throw AiException(AiException.Kind.OTHER, "Empty answer")
        return text
    }

    private fun block(p: Part): BetaContentBlockParam = when (p) {
        is Part.Text -> BetaContentBlockParam.ofText(p.text)
        is Part.Jpeg -> BetaContentBlockParam.ofImage(
            BetaImageBlockParam.builder()
                .source(
                    BetaBase64ImageSource.builder()
                        .mediaType(BetaBase64ImageSource.MediaType.IMAGE_JPEG)
                        .data(Base64.getEncoder().encodeToString(p.bytes))
                        .build(),
                )
                .build(),
        )
        is Part.Pdf -> BetaContentBlockParam.ofDocument(
            BetaRequestDocumentBlock.builder()
                .source(BetaBase64PdfSource.builder().data(Base64.getEncoder().encodeToString(p.bytes)).build())
                .title(p.title)
                .build(),
        )
    }

    override fun close() = client.close()

    companion object {
        const val MODEL = "claude-opus-5-5"
        private const val MAX_TOKENS = 16_000L
    }
}
