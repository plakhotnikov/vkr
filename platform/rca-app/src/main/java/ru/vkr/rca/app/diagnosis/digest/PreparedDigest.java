package ru.vkr.rca.app.diagnosis.digest;

import java.util.Map;

/**
 * Готовый запрос.
 *
 * @param user сообщение пользователя: алерты, подозреваемые, рёбра, сигналы
 * @param referenceTexts номер сигнала → строка: для проверки ссылок
 * @param estimatedTokens оценка всего однократного запроса
 */
public record PreparedDigest(String user, Map<String, String> referenceTexts, long estimatedTokens) {
}
