package ru.vkr.rca.app.domain.answer;

/** Отметка одной ссылки: существует ли; упомянут ли в ней сервис гипотезы. */
public record ReferenceMark(String ref, boolean exists, boolean onTopic) {
}
