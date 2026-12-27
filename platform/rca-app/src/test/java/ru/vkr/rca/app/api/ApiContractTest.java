package ru.vkr.rca.app.api;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.ResultActions;

import ru.vkr.rca.app.ApplicationTest;
import ru.vkr.rca.app.TestData;
import ru.vkr.rca.app.diagnosis.DiagnosisException;
import ru.vkr.rca.app.domain.run.RunErrorCode;

/** HTTP-контракт: все 11 операций, их ошибки и то, что отклонённый запрос не меняет базу. */
class ApiContractTest extends ApplicationTest {

    private static final String MANUAL = "\"service\":\"checkout\",\"at\":\"2026-12-26T12:00:00Z\"";

    private ResultActions investigate(String fields) throws Exception {
        return mvc.perform(post("/api/investigations").contentType(APPLICATION_JSON).content("{" + fields + "}"));
    }

    private String runId(String fields) throws Exception {
        return JsonPath.read(investigate(fields).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.run_id");
    }

    private void expectError(ResultActions result, int status, String code) throws Exception {
        result.andExpect(status().is(status)).andExpect(jsonPath("$.code", is(code))).andExpect(jsonPath("$.error").isString())
                .andExpect(jsonPath("$.details").isArray()).andExpect(jsonPath("$.length()", is(3)));
    }

    @Test
    void health() throws Exception {
        mvc.perform(get("/healthz")).andExpect(status().isOk()).andExpect(jsonPath("$.ok", is(true)))
                .andExpect(jsonPath("$.open_incidents", is(0))).andExpect(jsonPath("$.auto_strategy", is("S4")))
                .andExpect(jsonPath("$.strategies", contains("S1", "S2", "S3", "S4", "S5", "S6")));
    }

    @Test
    void investigationReturnsResultAndIsReadable() throws Exception {
        String body = investigate(MANUAL + ",\"strategy\":\"s4\",\"scenario\":\"payment-failure-50\",\"series\":\"t\"").andExpect(status().isOk())
                .andExpect(jsonPath("$.strategy", is("S4"))).andExpect(jsonPath("$.stop_reason", is("final_answer")))
                .andExpect(jsonPath("$.usage.input_tokens", is(100))).andExpect(jsonPath("$.tool_calls", is(3)))
                .andExpect(jsonPath("$.error", nullValue())).andExpect(jsonPath("$.error_code", nullValue()))
                .andExpect(jsonPath("$.context.signals_total", is(6))).andExpect(jsonPath("$.context.suspects[0].service", is("payment")))
                .andExpect(jsonPath("$.context.sources.k8s.ok", is(false)))
                .andExpect(jsonPath("$.answer.hypotheses[0].cause_group", is("code_error")))
                .andExpect(jsonPath("$.ref_check[0].unknown", contains("R9"))).andExpect(jsonPath("$.evaluation.hit_at_1", is(true)))
                .andReturn().getResponse().getContentAsString();
        String run = JsonPath.read(body, "$.run_id");
        String incident = JsonPath.read(body, "$.incident");
        assertThat(incident).startsWith("manual-");

        mvc.perform(get("/api/runs/{id}", run)).andExpect(status().isOk()).andExpect(jsonPath("$.runId", is(run)))
                .andExpect(jsonPath("$.incident.id", is(incident))).andExpect(jsonPath("$.limits.maxTime", is("PT5M")))
                .andExpect(jsonPath("$.startedAt").isString()).andExpect(jsonPath("$.stopReason", is("final_answer")))
                .andExpect(jsonPath("$.context.prompt", startsWith("Incident " + incident)))
                .andExpect(jsonPath("$.answer.hypotheses[0].id").isNumber()).andExpect(jsonPath("$.answer.missing", contains("traces")))
                .andExpect(jsonPath("$.calls[*].id", contains("D1", "D2", "D3")));
        mvc.perform(get("/api/runs").param("series", "t").param("scenario", "payment-failure-50").param("strategy", "S4").param("incident", incident))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].run_id", is(run)))
                .andExpect(jsonPath("$[0].services", contains("payment"))).andExpect(jsonPath("$[0].hit_at_1", is(true)));
        mvc.perform(get("/api/runs").param("series", "other")).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get("/api/incidents/{id}", incident)).andExpect(status().isOk()).andExpect(jsonPath("$.incident.id", is(incident)))
                .andExpect(jsonPath("$.late_alerts", hasSize(0))).andExpect(jsonPath("$.runs[0].run_id", is(run)));
        mvc.perform(get("/api/incidents").param("since", "2026-12-26T00:00:00Z")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", contains(incident))).andExpect(jsonPath("$[0].alerts", contains("ManualInvestigation:checkout")));
        mvc.perform(get("/api/incidents").param("since", "2100-01-01T00:00:00Z")).andExpect(jsonPath("$", hasSize(0)));
    }

    /** Повтор по сохранённому инциденту работает с теми же окнами и нового инцидента не создаёт. */
    @Test
    void savedIncidentIsReused() throws Exception {
        String first = JsonPath.read(investigate(MANUAL + ",\"strategy\":\"S1\"").andReturn().getResponse().getContentAsString(), "$.incident");
        investigate("\"incidentId\":\"" + first + "\",\"strategy\":\"S1\"").andExpect(status().isOk()).andExpect(jsonPath("$.incident", is(first)));
        assertThat(count("incident")).isEqualTo(1);
        assertThat(count("run")).isEqualTo(2);
    }

    @Test
    void firingAlertsAreTakenFromAlertmanager() throws Exception {
        when(telemetry.firingAlerts()).thenReturn(List.of(TestData.alert("A", "cart", TestData.T0)));
        investigate("\"fromAlertmanager\":true,\"strategy\":\"S1\"").andExpect(status().isOk());
        when(telemetry.firingAlerts()).thenReturn(List.of());
        expectError(investigate("\"fromAlertmanager\":true"), 400, "no_active_alerts");
        when(telemetry.firingAlerts()).thenThrow(new IllegalStateException("http://internal/secret"));
        expectError(investigate("\"fromAlertmanager\":true").andExpect(content().string(not(containsString("secret")))), 502, "telemetry_unavailable");
        assertThat(count("incident")).isEqualTo(1);
    }

    /** До рефакторинга неверная стратегия оставляла в базе инцидент. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '\'', value = {
            "'\"strategy\":\"S9\",\"service\":\"cart\"'                                   | unknown_strategy",
            "'\"scenario\":\"no-such\",\"service\":\"cart\"'                              | unknown_scenario",
            "'\"scenario\":\"../secret\",\"service\":\"cart\"'                            | unknown_scenario",
            "'\"strategy\":\"S6\",\"service\":\"cart\",\"disabledSources\":[\"logs\"]'    | unsupported_conditions",
            "'\"strategy\":\"S1\"'                                                        | incident_source_invalid",
            "'\"service\":\"cart\",\"incidentId\":\"i\"'                                  | incident_source_invalid",
            "'\"service\":\"cart\",\"fromAlertmanager\":true'                             | incident_source_invalid",
            "'\"incidentId\":\"i\",\"at\":\"2026-12-26T12:00:00Z\"'                       | incident_source_invalid",
            "'\"service\":\"cart\",\"at\":\"2100-01-01T00:00:00Z\"'                       | validation_failed",
            "'\"service\":\"\"'                                                           | validation_failed",
            "'\"service\":\"cart\",\"maxSteps\":0'                                        | validation_failed",
            "'\"service\":\"cart\",\"maxInputTokens\":-1'                                 | validation_failed",
            "'\"service\":\"cart\",\"disabledSources\":[\"xx\"]'                          | malformed_request",
            "'\"service\":\"cart\",\"disabledSources\":[null]'                            | malformed_request",
            "'\"service\":\"cart\",\"topology\":\"xx\"'                                   | malformed_request",
            "'\"service\":\"cart\",\"at\":\"вчера\"'                                      | malformed_request",
            "'\"service\":'                                                               | malformed_request"})
    void rejectedInvestigationChangesNothing(String fields, String code) throws Exception {
        expectError(investigate(fields), 400, code);
        assertThat(count("incident")).isZero();
        assertThat(count("run")).isZero();
    }

    @Test
    void validationNamesTheField() throws Exception {
        investigate("\"service\":\"cart\",\"maxSteps\":0").andExpect(jsonPath("$.details[*].field", contains("maxSteps")));
        investigate("\"service\":\"cart\",\"at\":\"вчера\"").andExpect(jsonPath("$.details[*].field", contains("at")));
    }

    /** Запрос принят, эксперимент не удался: 200, протокол с причиной сохранён, текста провайдера нет. */
    @Test
    void failedExperimentIsSavedWithItsReason() throws Exception {
        doThrow(new DiagnosisException(RunErrorCode.LLM_FAILED, "LLM отклонила запрос: HTTP 500", new IllegalStateException("raw provider body")))
                .when(llm).structured(any(), any(), any(), anyInt(), any());
        String run = JsonPath.read(investigate(MANUAL + ",\"strategy\":\"S4\"").andExpect(status().isOk())
                .andExpect(jsonPath("$.stop_reason", is("error"))).andExpect(jsonPath("$.error_code", is("llm_failed")))
                .andExpect(jsonPath("$.error", is("LLM отклонила запрос: HTTP 500"))).andExpect(content().string(not(containsString("raw provider"))))
                .andReturn().getResponse().getContentAsString(), "$.run_id");
        mvc.perform(get("/api/runs/{id}", run)).andExpect(jsonPath("$.errorCode", is("llm_failed"))).andExpect(jsonPath("$.answer", nullValue()))
                .andExpect(jsonPath("$.calls", hasSize(3)));
        doThrow(new IllegalStateException("jdbc:secret")).when(llm).structured(any(), any(), any(), anyInt(), any());
        investigate(MANUAL + ",\"strategy\":\"S4\"").andExpect(status().isOk()).andExpect(jsonPath("$.error_code", is("internal")))
                .andExpect(content().string(not(containsString("secret"))));
    }

    @Test
    void reviewIsSavedReplacedAndListed() throws Exception {
        String run = runId(MANUAL + ",\"strategy\":\"S4\"");
        String protocol = mvc.perform(get("/api/runs/{id}", run)).andReturn().getResponse().getContentAsString();
        Integer hypothesis = JsonPath.read(protocol, "$.answer.hypotheses[0].id");
        for (int score : new int[] {1, 2}) {
            mvc.perform(put("/api/hypotheses/{id}/review", hypothesis).contentType(APPLICATION_JSON)
                    .content("{\"engineer\":\"ivanov\",\"causeCorrect\":true,\"recommendationScore\":" + score + "}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.ok", is(true)));
        }
        mvc.perform(get("/api/runs/{id}/reviews", run)).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].recommendation_score", is(2))).andExpect(jsonPath("$[0].engineer", is("ivanov")))
                .andExpect(jsonPath("$[0].hypothesis_id", is(hypothesis)));
        mvc.perform(get("/api/runs/unknown/reviews")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"engineer\":\"i\",\"recommendationScore\":3}", "{\"engineer\":\"i\",\"recommendationScore\":-1}", "{\"engineer\":\"\"}",
            "{\"causeCorrect\":true}"})
    void wrongReviewIsRejected(String review) throws Exception {
        expectError(mvc.perform(put("/api/hypotheses/1/review").contentType(APPLICATION_JSON).content(review)), 400, "validation_failed");
    }

    @Test
    void unknownObjectsAreNotFound() throws Exception {
        expectError(investigate("\"incidentId\":\"no\""), 404, "not_found");
        expectError(mvc.perform(get("/api/incidents/no")), 404, "not_found");
        expectError(mvc.perform(get("/api/runs/no")), 404, "not_found");
        expectError(mvc.perform(get("/api/scenarios/no")), 404, "not_found");
        expectError(mvc.perform(put("/api/hypotheses/999999/review").contentType(APPLICATION_JSON).content("{\"engineer\":\"i\"}")), 404, "not_found");
        expectError(mvc.perform(get("/api/no-such")), 404, "not_found");
    }

    @Test
    void wrongTypesAndMethodsHaveTheSameErrorFormat() throws Exception {
        expectError(mvc.perform(get("/api/incidents").param("since", "вчера")), 400, "validation_failed");
        expectError(mvc.perform(put("/api/hypotheses/abc/review").contentType(APPLICATION_JSON).content("{\"engineer\":\"i\"}")), 400,
                "validation_failed");
        expectError(mvc.perform(get("/alerts")), 405, "request_failed");
        expectError(mvc.perform(post("/api/investigations").content("x")), 415, "request_failed");
    }

    @Test
    void scenarios() throws Exception {
        mvc.perform(get("/api/scenarios")).andExpect(status().isOk()).andExpect(jsonPath("$", hasItems("cart-failure", "payment-failure-50")));
        mvc.perform(get("/api/scenarios/payment-failure-50")).andExpect(status().isOk()).andExpect(jsonPath("$.id", is("payment-failure-50")))
                .andExpect(jsonPath("$.ground_truth.service", is("payment"))).andExpect(jsonPath("$.inject.kind").isString());
    }

    /** Swagger UI работает от того же файла, из которого сгенерированы интерфейсы. */
    @Test
    void swaggerUiServesTheContract() throws Exception {
        mvc.perform(get("/openapi.yaml")).andExpect(status().isOk()).andExpect(content().string(containsString("operationId: startInvestigation")));
        mvc.perform(get("/swagger-ui.html")).andExpect(status().isOk()).andExpect(content().string(containsString("/openapi.yaml")));
        mvc.perform(get("/webjars/swagger-ui/swagger-ui-bundle.js")).andExpect(status().isOk());
    }

    @Test
    void webhookFormatsAreChecked() throws Exception {
        String alert = "{\"status\":\"firing\",\"labels\":{\"alertname\":\"A\"},\"startsAt\":\"2026-12-26T12:00:00Z\"}";
        for (String body : List.of("{\"status\":\"firing\",\"alerts\":[" + alert + "]}", "{\"groupKey\":\"\",\"status\":\"firing\",\"alerts\":[]}",
                "{\"groupKey\":\"g\",\"status\":\"firing\"}", "{\"groupKey\":\"g\",\"status\":\"firing\",\"alerts\":[{\"status\":\"firing\"}]}")) {
            expectError(mvc.perform(post("/alerts").contentType(APPLICATION_JSON).content(body)), 400, "validation_failed");
        }
        for (String body : List.of("{\"groupKey\":\"g\",\"status\":\"other\",\"alerts\":[]}", "{\"groupKey\":\"g\",\"status\":\"firing\",\"alerts\":[null]}")) {
            expectError(mvc.perform(post("/alerts").contentType(APPLICATION_JSON).content(body)), 400, "malformed_request");
        }
        assertThat(count("webhook_event")).isZero();
        mvc.perform(post("/alerts").contentType(APPLICATION_JSON).content("{\"groupKey\":\"g\",\"status\":\"resolved\",\"alerts\":[]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status", is("resolved"))).andExpect(jsonPath("$.late_alerts", is(0)))
                .andExpect(content().json("{\"incident\":null}"));
    }
}
