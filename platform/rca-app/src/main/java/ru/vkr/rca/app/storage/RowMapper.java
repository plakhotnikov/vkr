package ru.vkr.rca.app.storage;

import java.util.List;

import org.mapstruct.Mapper;

import ru.vkr.rca.app.domain.evaluation.StepHit;
import ru.vkr.rca.app.domain.run.RunError;
import ru.vkr.rca.app.domain.run.RunErrorCode;
import ru.vkr.rca.app.domain.run.RunStep;
import ru.vkr.rca.app.domain.run.RunTiming;

/** Форматы колонок ↔ домен. */
@Mapper
interface RowMapper {

    StepDetails details(RunStep step);

    TimingRow row(RunTiming timing);

    RunTiming timing(TimingRow row);

    StepHit stepHit(StepHitRow row);

    StepHitRow row(StepHit hit);

    List<StepHit> stepHits(List<StepHitRow> rows);

    List<StepHitRow> rows(List<StepHit> hits);

    /** @param code null — запуск сделан до миграции V2 */
    static RunError error(String code, String message) {
        return message == null ? null : new RunError(RunErrorCode.of(code), message);
    }
}
