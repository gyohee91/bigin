package com.ghyinc.finance.global.monitor;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobExecutionListener;
import org.springframework.stereotype.Component;

/**
 * 모든 배치 Job의 종료 결과를 모니터링에 보고한다. 실패는 에러 이벤트로, 성공은 성공 게이지로.
 * Job 단위로 한 번만 보고한다 (아이템마다 보고하면 한 번의 장애에 수만 건이 들어온다).
 * 스킵된 아이템이 있어도 Job이 COMPLETED면 성공으로 본다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JobFailureReportingListener implements JobExecutionListener {
    private final ErrorReporter errorReporter;
    private final JobHealthRecorder healthRecorder;

    @Override
    public void afterJob(JobExecution jobExecution) {
        try {
            String jobName = jobExecution.getJobInstance().getJobName();
            if (jobExecution.getStatus().isUnsuccessful()) {
                errorReporter.recordJobFailure(jobName,
                        jobExecution.getAllFailureExceptions().stream().findFirst().orElse(null));
            } else {
                healthRecorder.recordSuccess(jobName);
            }
        } catch (Exception e) {
            // 모니터링 때문에 Job 종료 처리가 실패하면 안 된다
            log.warn("[JobMonitor] 배치 결과 보고 실패", e);
        }
    }
}
