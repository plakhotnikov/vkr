package ru.vkr.rca.app.application;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ru.vkr.rca.app.application.error.NotFoundException;
import ru.vkr.rca.app.domain.run.RunFilter;
import ru.vkr.rca.app.domain.run.RunRecord;
import ru.vkr.rca.app.domain.run.RunSummary;
import ru.vkr.rca.app.storage.RunRepository;
import ru.vkr.rca.app.storage.RunSummaryReader;

/** Протоколы запусков: сохранение одной транзакцией, чтение, сводка. */
@Service
public class RunService {

    private final RunRepository runs;
    private final RunSummaryReader summaries;

    RunService(RunRepository runs, RunSummaryReader summaries) {
        this.runs = runs;
        this.summaries = summaries;
    }

    @Transactional
    public void save(RunRecord run) {
        runs.insert(run);
    }

    @Transactional(readOnly = true)
    public RunRecord get(String runId) {
        return runs.find(runId).orElseThrow(() -> new NotFoundException("запуска", runId));
    }

    @Transactional(readOnly = true)
    public List<RunSummary> find(RunFilter filter) {
        return summaries.find(filter);
    }
}
