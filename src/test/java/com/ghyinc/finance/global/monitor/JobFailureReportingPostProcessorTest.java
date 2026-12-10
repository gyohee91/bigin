package com.ghyinc.finance.global.monitor;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.job.AbstractJob;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class JobFailureReportingPostProcessorTest {
    private final ObjectProvider<JobFailureReportingListener> provider = mock(ObjectProvider.class);

    @Test
    @DisplayName("Job 빈에는 공용 리스너를 붙인다")
    void registersListener() {
        JobFailureReportingListener listener = mock(JobFailureReportingListener.class);
        when(provider.getObject()).thenReturn(listener);
        AbstractJob job = mock(AbstractJob.class);

        Object result = new JobFailureReportingPostProcessor(provider).postProcessAfterInitialization(job, "job");

        assertThat(result).isSameAs(job);
        verify(job).registerJobExecutionListener(listener);
    }

    @Test
    @DisplayName("Job 이 아닌 빈은 건드리지 않는다")
    void ignoresOtherBeans() {
        Object bean = new Object();

        Object result = new JobFailureReportingPostProcessor(provider).postProcessAfterInitialization(bean, "bean");

        assertThat(result).isSameAs(bean);
        verifyNoInteractions(provider);
    }
}