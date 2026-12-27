package ru.vkr.rca.app.diagnosis.digest;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import ru.vkr.rca.app.config.RcaProperties;
import ru.vkr.rca.app.domain.ranking.SuspectRanker.Ranking;
import ru.vkr.rca.app.domain.ranking.SuspectRanker.Suspect;
import ru.vkr.rca.app.domain.run.RunContext;
import ru.vkr.rca.app.domain.run.SourceStatus;

/**
 * Снимок подготовки данных S1, S3–S5: подозреваемые, упаковка, запрос целиком.
 *
 * @param candidates число кандидатов в подозреваемые
 * @param settings настройки отбора на момент запуска
 * @param fixedTokens вес обязательной части; null — запрос не собирался (S1)
 * @param packing null — запрос не собирался или обязательная часть не влезла в лимит
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record DigestContext(Set<String> alertServices, int signalsTotal, Map<String, SourceStatus> sources, int graphEdges, String rankingNote,
        int candidates, List<Suspect> suspects, RcaProperties.OneShot settings, Long fixedTokens, @JsonUnwrapped Packing packing)
        implements RunContext {

    /** Что вошло в запрос. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Packing(long signalBudget, @JsonProperty("signals_packed") int lines, long signalsPackedGuaranteed, long signalTokens,
            long estimatedInputTokens, List<String> suspectsWithoutSignal, String prompt) {
    }

    static DigestContext of(TelemetryCollector.Collected data, Ranking ranking, RcaProperties.OneShot settings) {
        return new DigestContext(ranking.alertServices(), data.signals().size(), data.sources(), data.graph().edges().size(), ranking.note(),
                ranking.candidates().size(), ranking.suspects(), settings, null, null);
    }

    DigestContext withFixedTokens(long tokens) {
        return new DigestContext(alertServices, signalsTotal, sources, graphEdges, rankingNote, candidates, suspects, settings, tokens, null);
    }

    DigestContext withPacking(Packing packed) {
        return new DigestContext(alertServices, signalsTotal, sources, graphEdges, rankingNote, candidates, suspects, settings, fixedTokens,
                packed);
    }

    @Override
    public Integer signalsPacked() {
        return packing == null ? null : packing.lines();
    }
}
