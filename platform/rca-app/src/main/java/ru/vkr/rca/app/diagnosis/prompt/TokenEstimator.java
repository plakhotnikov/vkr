package ru.vkr.rca.app.diagnosis.prompt;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;

/**
 * Подсчёт входных токенов до отправки (docs/4.2, раздел 6: «считаем токенизатором до отправки,
 * лишнее не кладём»). Токенизатор o200k_base — семейства GPT-4o/GPT-5. Подсчёт по сериализованному
 * JSON запроса чуть завышает (служебные символы), это безопасная сторона для лимита; факт — из usage.
 */
public final class TokenEstimator {

    private static final Encoding ENCODING = Encodings.newDefaultEncodingRegistry().getEncoding(EncodingType.O200K_BASE);

    private TokenEstimator() {
    }

    public static long count(String text) {
        return ENCODING.countTokensOrdinary(text);
    }
}
