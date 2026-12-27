package ru.vkr.rca.telemetry.provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Event;
import io.fabric8.kubernetes.api.model.ObjectReference;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import ru.vkr.rca.telemetry.config.TelemetryProperties;
import ru.vkr.rca.telemetry.model.K8sEvent;
import ru.vkr.rca.telemetry.model.Provenance;
import ru.vkr.rca.telemetry.model.ServiceRef;

/** Kubernetes API: вершины графа (сервисы), поды и события — деплой, OOMKilled, перезапуски. */
@Component
public class K8sProvider implements ClusterProvider {

    private static final List<String> SERVICE_LABELS = List.of("app.kubernetes.io/component", "app.kubernetes.io/name", "app");

    private final TelemetryProperties props;
    private final KubernetesClient client;
    private final Map<String, String> podService = new ConcurrentHashMap<>();

    public K8sProvider(TelemetryProperties props) {
        this.props = props;
        Config config = Config.autoConfigure(props.kubeContext());
        config.setNoProxy(new String[] {"127.0.0.1", "localhost"}); // API kind на localhost, мимо прокси хоста
        this.client = new KubernetesClientBuilder().withConfig(config).build();
    }

    @PreDestroy
    void close() {
        client.close();
    }

    private static String labelsService(Map<String, String> labels) {
        if (labels == null) {
            return null;
        }
        return SERVICE_LABELS.stream().map(labels::get).filter(v -> v != null && !v.isBlank()).findFirst().orElse(null);
    }

    String serviceOf(ObjectReference obj) {
        String kind = obj.getKind(), name = obj.getName();
        return switch (kind == null ? "" : kind) {
            case "Pod" -> podService.computeIfAbsent(name, n -> {
                Pod p = client.pods().inNamespace(props.namespace()).withName(n).get();
                return p == null ? guessFromPodName(n) : labelsService(p.getMetadata().getLabels());
            });
            case "Deployment", "StatefulSet", "DaemonSet" -> name;
            case "ReplicaSet" -> name.substring(0, Math.max(0, name.lastIndexOf('-')));
            default -> null;
        };
    }

    /** Под уже удалён: имя вида {@code payment-767f6464f-2zczj} → {@code payment}. */
    static String guessFromPodName(String pod) {
        String[] parts = pod.split("-");
        if (parts.length >= 3) {
            return String.join("-", java.util.Arrays.copyOf(parts, parts.length - 2));
        }
        return null;
    }

    @Override
    public List<Map<String, Object>> services() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Deployment d : client.apps().deployments().inNamespace(props.namespace()).list().getItems()) {
            Map<String, Object> m = new LinkedHashMap<>();
            String svc = labelsService(d.getMetadata().getLabels());
            m.put("service", svc == null ? d.getMetadata().getName() : svc);
            m.put("deployment", d.getMetadata().getName());
            m.put("replicas", d.getSpec().getReplicas());
            m.put("ready", d.getStatus().getReadyReplicas() == null ? 0 : d.getStatus().getReadyReplicas());
            m.put("image", d.getSpec().getTemplate().getSpec().getContainers().getFirst().getImage());
            m.put("generation", d.getMetadata().getGeneration());
            out.add(m);
        }
        return out;
    }

    @Override
    public List<Map<String, Object>> pods() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Pod p : client.pods().inNamespace(props.namespace()).list().getItems()) {
            List<ContainerStatus> cs = p.getStatus().getContainerStatuses() == null ? List.of() : p.getStatus().getContainerStatuses();
            String last = cs.stream()
                    .filter(c -> c.getLastState() != null && c.getLastState().getTerminated() != null)
                    .map(c -> c.getLastState().getTerminated().getReason()).findFirst().orElse(null);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pod", p.getMetadata().getName());
            m.put("service", labelsService(p.getMetadata().getLabels()));
            m.put("phase", p.getStatus().getPhase());
            m.put("ready", !cs.isEmpty() && cs.stream().allMatch(ContainerStatus::getReady));
            m.put("restarts", cs.stream().mapToInt(ContainerStatus::getRestartCount).sum());
            m.put("last_termination", last);
            out.add(m);
        }
        return out;
    }

    @Override
    public List<K8sEvent> events(Instant start, Instant end) {
        List<K8sEvent> out = new ArrayList<>();
        for (Event e : client.v1().events().inNamespace(props.namespace()).list().getItems()) {
            String ts = e.getLastTimestamp() != null ? e.getLastTimestamp()
                    : e.getEventTime() != null ? e.getEventTime().getTime()
                    : e.getFirstTimestamp() != null ? e.getFirstTimestamp() : e.getMetadata().getCreationTimestamp();
            if (ts == null) {
                continue;
            }
            Instant t = Instant.parse(ts.endsWith("Z") ? ts : ts.replaceAll("\\.\\d+$", "") + "Z");
            if (t.isBefore(start) || t.isAfter(end)) {
                continue;
            }
            ObjectReference obj = e.getInvolvedObject();
            String msg = e.getMessage() == null ? "" : e.getMessage();
            out.add(new K8sEvent(new ServiceRef(props.cluster(), props.namespace(), serviceOf(obj)), t, e.getType(),
                    e.getReason(), obj.getKind() + "/" + obj.getName(), msg.length() > 300 ? msg.substring(0, 300) : msg,
                    new Provenance("k8s", "events", e.getMetadata().getUid())));
        }
        out.sort(Comparator.comparing(K8sEvent::t));
        return out;
    }

    @Override
    public List<K8sEvent> terminations(Instant start, Instant end) {
        List<K8sEvent> out = new ArrayList<>();
        for (Pod p : client.pods().inNamespace(props.namespace()).list().getItems()) {
            String svc = labelsService(p.getMetadata().getLabels());
            List<ContainerStatus> cs = p.getStatus().getContainerStatuses() == null ? List.of() : p.getStatus().getContainerStatuses();
            for (ContainerStatus c : cs) {
                if (c.getLastState() == null || c.getLastState().getTerminated() == null) {
                    continue;
                }
                var term = c.getLastState().getTerminated();
                if (term.getFinishedAt() == null) {
                    continue;
                }
                Instant t = Instant.parse(term.getFinishedAt());
                if (t.isBefore(start) || t.isAfter(end)) {
                    continue;
                }
                out.add(new K8sEvent(new ServiceRef(props.cluster(), props.namespace(), svc), t, "Warning",
                        String.valueOf(term.getReason()), "Pod/" + p.getMetadata().getName(),
                        "container %s terminated: reason=%s exitCode=%s restarts=%d".formatted(c.getName(), term.getReason(),
                                term.getExitCode(), c.getRestartCount()),
                        new Provenance("k8s", "pods/" + p.getMetadata().getName() + "/lastState", c.getContainerID())));
            }
        }
        out.sort(Comparator.comparing(K8sEvent::t));
        return out;
    }

    @Override
    public Map<String, Object> health() {
        return Map.of("ok", true, "version", client.getKubernetesVersion().getGitVersion());
    }
}
