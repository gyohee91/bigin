package com.ghyinc.finance.global.monitor;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobInstance;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class JobFailureReportingListenerTest {
    private final ErrorReporter reporter = mock(ErrorReporter.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final JobHealthRecorder health = new JobHealthRecorder(registry, Clock.systemUTC());
    private final JobFailureReportingListener listener = new JobFailureReportingListener(reporter, health);

    @Test
    @DisplayName("실패한 Job 은 첫 실패 예외와 함께 보고하고, 성공 게이지는 남기지 않는다")
    void failed() {
        listener.afterJob(execution("kcbCreditJob", BatchStatus.FAILED, new IllegalStateException("boom")));

        verify(reporter).recordJobFailure(eq("kcbCreditJob"), any(IllegalStateException.class));
        assertThat(registry.find("job.last.success.timestamp").gauge()).isNull();
    }

    @Test
    @DisplayName("실패했지만 예외가 없어도 보고한다")
    void failedWithoutException() {
        listener.afterJob(execution("kcbCreditJob", BatchStatus.FAILED));

        verify(reporter).recordJobFailure("kcbCreditJob", null);
    }

    @Test
    @DisplayName("성공한 Job 은 마지막 성공 게이지를 남기고 실패 보고는 하지 않는다")
    void completed() {
        listener.afterJob(execution("kcbCreditJob", BatchStatus.COMPLETED));

        assertThat(registry.get("job.last.success.timestamp").tag("job", "kcbCreditJob").gauge()).isNotNull();
        verifyNoInteractions(reporter);
    }

    private JobExecution execution(String jobName, BatchStatus status, Throwable... failures) {
        JobInstance instance = mock(JobInstance.class);
        when(instance.getJobName()).thenReturn(jobName);
        JobExecution execution = mock(JobExecution.class);
        when(execution.getJobInstance()).thenReturn(instance);
        when(execution.getStatus()).thenReturn(status);
        when(execution.getAllFailureExceptions()).thenReturn(List.of(failures));
        return execution;
    }
}