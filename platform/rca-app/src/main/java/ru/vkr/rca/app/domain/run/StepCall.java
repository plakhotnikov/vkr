package ru.vkr.rca.app.domain.run;

/** Вызов инструмента в шаге. @param id null — {@code final_answer} */
public record StepCall(String id, String name, Boolean ok) {
}
