package com.example.yisheng.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.example.yisheng.R
import com.example.yisheng.audio.AudioFailure
import com.example.yisheng.core.ApiError
import com.example.yisheng.core.TranslationError
import com.example.yisheng.session.TranslationChannel

/** 一句给用户看的话：要么是本地化的字符串资源，要么是服务器给的原文。 */
sealed interface UiText {
    data class Resource(@StringRes val id: Int) : UiText
    data class Plain(val text: String) : UiText

    @Composable
    fun resolve(): String = when (this) {
        is Resource -> stringResource(id)
        is Plain -> text
    }
}

/** 把各层的错误翻成给用户看的一句话。 */
object ErrorText {
    fun of(error: Throwable): UiText = when (error) {
        is ApiError -> of(error)
        is TranslationError -> UiText.Resource(
            when (error) {
                is TranslationError.QuotaExceeded -> R.string.quota_used_up
                is TranslationError.Unauthorized -> R.string.err_session_expired
                is TranslationError.Upstream, is TranslationError.Server -> R.string.err_translation_unavailable
                else -> R.string.err_translation_network
            }
        )
        is AudioFailure.NoInput -> UiText.Resource(R.string.err_no_microphone)
        is AudioFailure -> UiText.Resource(R.string.err_audio_engine)
        else -> UiText.Resource(R.string.err_generic)
    }

    private fun of(error: ApiError): UiText {
        val id = when (error.code) {
            "network" -> R.string.err_network
            "invalid_credentials" -> R.string.err_invalid_credentials
            "email_taken" -> R.string.err_email_taken
            "invalid_code" -> R.string.err_invalid_code
            "quota_exceeded" -> R.string.quota_used_up
            "service_quota_exceeded" -> R.string.err_service_quota
            "invite_required" -> R.string.err_invite_required
            "invite_invalid" -> R.string.err_invite_invalid
            "direct_disabled" -> R.string.err_direct_disabled
            "rate_limited" -> R.string.err_rate_limited
            "session_expired", "not_signed_in", "unauthorized" -> R.string.err_session_expired
            "openai_not_configured", "upstream_error", "upstream_unreachable" -> R.string.err_translation_unavailable
            else -> null
        }
        return when {
            id != null -> UiText.Resource(id)
            // 其余情况（例如参数校验）直接显示服务器给出的说明。
            error.message.isNotEmpty() -> UiText.Plain(error.message)
            else -> UiText.Resource(R.string.err_generic)
        }
    }

    fun of(failure: TranslationChannel.Failure): UiText = UiText.Resource(
        when (failure) {
            TranslationChannel.Failure.QUOTA -> R.string.quota_used_up
            TranslationChannel.Failure.SIGNED_OUT -> R.string.err_session_expired
            TranslationChannel.Failure.UNAVAILABLE -> R.string.err_translation_unavailable
            TranslationChannel.Failure.NETWORK -> R.string.err_translation_network
            TranslationChannel.Failure.DIRECT_DISABLED -> R.string.err_direct_disabled
        }
    )
}
