package ru.vkr.rca.app.diagnosis.digest;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import ru.vkr.rca.app.diagnosis.digest.TelemetryCollector.Collected;
import ru.vkr.rca.app.domain.graph.CallGraph.EdgeStat;
import ru.vkr.rca.app.domain.incident.Alert;
import ru.vkr.rca.app.domain.incident.Incident;
import ru.vkr.rca.app.domain.ranking.SuspectRanker.Ranking;
import ru.vkr.rca.app.domain.ranking.SuspectRanker.Suspect;
import ru.vkr.rca.app.domain.run.SourceStatus;

/** Текст сообщения пользователя. Формулировки — часть версии промпта: меняются только вместе с ней. */
public final class DigestPrompt {

    private DigestPrompt() {
    }

    /** Алерт строкой: общая для S2–S6. */
    public static String alertLine(Alert alert) {
        Map<String, String> labels = new LinkedHashMap<>(alert.labels());
        labels.remove("alertname");
        labels.remove("severity");
        return "- %s severity=%s labels=%s started=%s %s".formatted(alert.name(), alert.severity(), labels, alert.startsAt(),
                alert.annotations().getOrDefault("summary", ""));
    }

    /** Общее начало запроса S2–S5: алерты, окна, недоступные источники. */
    public static String incidentHeader(Incident incident, Map<String, SourceStatus> sources) {
        StringBuilder text = new StringBuilder("Incident ").append(incident.id()).append(". Firing alerts:\n");
        incident.alerts().forEach(a -> text.append(alertLine(a)).append('\n'));
        text.append("Analysis window W: %s .. %s (UTC). Baseline B: %s .. %s.\n".formatted(incident.window().start(), incident.window().end(),
                incident.baseline().start(), incident.baseline().end()));
        List<String> unavailable = sources.entrySet().stream().filter(s -> !s.getValue().ok())
                .map(s -> s.getKey() + " (" + s.getValue().error() + ")").toList();
        if (!unavailable.isEmpty()) {
            text.append("Unavailable data sources: ").append(String.join("; ", unavailable)).append('\n');
        }
        return text.toString();
    }

    /** Обязательная часть: алерты, подозреваемые, рёбра между кандидатами. */
    static String fixedPart(Incident incident, Ranking ranking, Collected data, int edgeLimit) {
        StringBuilder text = new StringBuilder(incidentHeader(incident, data.sources()));
        text.append('\n').append(ranking.usedGraph()
                ? "Suspects ranked by rules (deepest anomalous service along the call graph; anomaly = max signal score):\n"
                : "Suspects ranked by rules (by anomaly = max signal score; no call graph):\n");
        int number = 0;
        for (Suspect s : ranking.suspects()) {
            text.append(String.format(Locale.ROOT, "%d. %s rank=%.2f anomaly=%.2f%s%s%s\n", ++number, s.service(), s.rank(), s.anomaly(),
                    s.alerted() ? " alerted" : "", s.k8s() ? " k8s_event" : "", s.worstCallee() == null ? ""
                            : String.format(Locale.ROOT, " worst_callee=%s(%.2f)", s.worstCallee(), s.worstCalleeAnomaly())));
        }
        if (ranking.suspects().isEmpty()) {
            text.append("(none: no anomalous services found)\n");
        }
        appendEdges(text, incident, ranking, data, edgeLimit);
        return text.toString();
    }

    /** Обязательная часть и сигналы. */
    static String full(String fixedPart, String signals) {
        return fixedPart + "\nSignals (anomalies vs baseline; cite ids as evidence):\n" + (signals.isBlank() ? "(none)\n" : signals);
    }

    private static void appendEdges(StringBuilder text, Incident incident, Ranking ranking, Collected data, int limit) {
        List<EdgeStat> edges = new ArrayList<>(data.graph().among(ranking.candidates()));
        if (edges.isEmpty()) {
            return;
        }
        edges.sort((x, y) -> Double.compare(Math.abs(y.failRatioW() - y.failRatioB()), Math.abs(x.failRatioW() - x.failRatioB())));
        double baselineMinutes = minutes(incident.baseline().length());
        double windowMinutes = minutes(incident.window().length());
        text.append("\nCall graph edges among candidates (client -> server: calls/min and failed share, baseline B -> window W):\n");
        for (EdgeStat e : edges.subList(0, Math.min(limit, edges.size()))) {
            text.append(e.client()).append(" -> ").append(e.server()).append(e.async() ? " (async)" : "").append(e.declared()
                    ? ": declared by hand, no call statistics\n"
                    : String.format(Locale.ROOT, ": %.1f/min %s -> %.1f/min %s\n", e.reqB() / baselineMinutes, percent(e.failRatioB()),
                            e.reqW() / windowMinutes, percent(e.failRatioW())));
        }
    }

    private static double minutes(Duration length) {
        return Math.max(1, length.toSeconds() / 60.0);
    }

    private static String percent(double share) {
        return String.format(Locale.ROOT, share > 0 && share < 0.01 ? "%.1f%% failed" : "%.0f%% failed", share * 100);
    }
}
