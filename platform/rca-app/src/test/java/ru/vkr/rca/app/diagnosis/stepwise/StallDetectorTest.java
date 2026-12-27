package ru.vkr.rca.app.diagnosis.stepwise;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class StallDetectorTest {

    private static boolean stalled(List<String> tops, List<Boolean> newEvidence) {
        StallDetector detector = new StallDetector(3);
        for (int i = 0; i < tops.size(); i++) {
            detector.step(tops.get(i), newEvidence.get(i));
        }
        return detector.stalled();
    }

    @Test
    void needsSameTopAndNoNewEvidence() {
        List<Boolean> none = List.of(false, false, false);
        assertThat(stalled(List.of("a/x", "a/x", "a/x"), none)).isTrue();
        assertThat(stalled(List.of("a/x", "a/x", "a/x"), List.of(false, true, false))).isFalse();
        assertThat(stalled(List.of("b/x", "a/x", "a/x"), none)).isFalse();
        assertThat(stalled(Arrays.asList(null, null, null), none)).isFalse();
        assertThat(stalled(List.of("a/x", "a/x"), none)).isFalse();
        assertThat(stalled(List.of("b/x", "a/x", "a/x", "a/x"), List.of(true, false, false, false))).isTrue();
    }

    @Test
    void emptyToolResultsAreRecognised() {
        assertThat(StepwiseDialog.isEmpty("{\"query\":\"q\",\"lines\":[]}")).isTrue();
        assertThat(StepwiseDialog.isEmpty("{\"lines\":[{\"msg\":\"x\"}]}")).isFalse();
    }
}
