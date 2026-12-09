package com.ghyinc.finance.domain.errormonitor.repository;

import com.ghyinc.finance.domain.errormonitor.dto.ErrorMinuteCount;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorEvent;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.global.config.ClockConfig;
import com.ghyinc.finance.global.config.JpaConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(properties = "spring.sql.init.mode=never")
@Import({JpaConfig.class, ClockConfig.class})
class ErrorEventRepositoryTest {
    static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 1, 10, 0);
    static final LocalDateTime TO = LocalDateTime.of(2026, 12, 1, 11, 0);

    @Autowired
    ErrorEventRepository repository;

    private void save(String type, LocalDateTime at) {
        repository.save(ErrorEvent.builder()
                .errorType(type)
                .source(ErrorSource.values()[0])
                .httpStatus(500)
                .path("/p")
                .message("m")
                .requestId("r")
                .occurredAt(at)
                .build());
    }

    private static long count(List<ErrorMinuteCount> rows, String type, int minute) {
        return rows.stream()
                .filter(r -> r.errorType().equals(type) && r.minute() == minute)
                .mapToLong(ErrorMinuteCount::count)
                .sum();
    }

    @Test
    @DisplayName("errorType x 분 단위로 묶어 건수를 센다")
    void groupsByTypeAndMinute() {
        save("A", FROM.plusMinutes(1).plusSeconds(5));
        save("A", FROM.plusMinutes(1).plusSeconds(55));
        save("A", FROM.plusMinutes(2));
        save("B", FROM.plusMinutes(1));

        List<ErrorMinuteCount> rows = repository.aggregatePerMinute(FROM, TO);

        assertThat(rows).hasSize(3);
        assertThat(count(rows, "A", 1)).isEqualTo(2);
        assertThat(count(rows, "A", 2)).isEqualTo(1);
        assertThat(count(rows, "B", 1)).isEqualTo(1);
    }

    @Test
    @DisplayName("구간은 [from, to) - from 은 포함, to 는 미포함")
    void halfOpenRange() {
        save("A", FROM);                  // 포함
        save("A", TO.minusSeconds(1));    // 포함
        save("A", TO);                    // 제외
        save("A", FROM.minusSeconds(1));  // 제외

        List<ErrorMinuteCount> rows = repository.aggregatePerMinute(FROM, TO);

        assertThat(rows.stream().mapToLong(ErrorMinuteCount::count).sum()).isEqualTo(2);
    }

    @Test
    @DisplayName("타입 필터 쿼리는 해당 errorType 만 센다")
    void filtersByType() {
        save("A", FROM.plusMinutes(1));
        save("B", FROM.plusMinutes(1));

        List<ErrorMinuteCount> rows = repository.aggregatePerMinuteByType("A", FROM, TO);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).errorType()).isEqualTo("A");
    }

    @Test
    @DisplayName("시/일 경계를 넘어도 분 단위 키가 정확하다")
    void crossesHourAndDay() {
        LocalDateTime lateNight = LocalDateTime.of(2026, 12, 1, 23, 59);
        save("A", lateNight);
        save("A", lateNight.plusMinutes(1));   // 12/2 00:00

        List<ErrorMinuteCount> rows = repository.aggregatePerMinute(lateNight, lateNight.plusMinutes(2));

        assertThat(rows).hasSize(2);
        assertThat(rows).anySatisfy(r -> {
            assertThat(r.minuteStart()).isEqualTo(LocalDateTime.of(2026, 12, 2, 0, 0));
            assertThat(r.count()).isEqualTo(1L);
        });
    }
}