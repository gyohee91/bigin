package com.ghyinc.finance.domain.errormonitor.repository;

import com.ghyinc.finance.domain.errormonitor.dto.ErrorMinuteCount;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface ErrorEventRepository extends JpaRepository<ErrorEvent, Long> {
    long countByErrorTypeAndOccurredAtGreaterThanEqual(String errorType, LocalDateTime occurredAt);

    /**
     * errorType x 분 단위 건수. [errorType, year, month, day, hour, minute, count] 행.
     * year/month/day/hour/minute()는 DB 종속 함수 없이 hibernate가 방언별로 변환한다.
     * 구간은 [from, to) 반열림
     */
    @Query("""
           SELECT new com.ghyinc.finance.domain.errormonitor.dto.ErrorMinuteCount(
                    t.errorType, year(t.occurredAt), month(t.occurredAt), day(t.occurredAt),
                    hour(t.occurredAt), minute(t.occurredAt), count(t)
                )
           FROM ErrorEvent t
           WHERE t.occurredAt >= :from AND t.occurredAt < :to
           GROUP BY t.errorType, year(t.occurredAt), month(t.occurredAt), day(t.occurredAt),
                    hour(t.occurredAt), minute(t.occurredAt)
           """)
    List<ErrorMinuteCount> aggregatePerMinute(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("""
           SELECT new com.ghyinc.finance.domain.errormonitor.dto.ErrorMinuteCount(
                    t.errorType, year(t.occurredAt), month(t.occurredAt), day(t.occurredAt),
                    hour(t.occurredAt), minute(t.occurredAt), count(t)
                )
           FROM ErrorEvent t
           WHERE t.errorType = :errorType AND t.occurredAt >= :from AND t.occurredAt < :to
           GROUP BY t.errorType, year(t.occurredAt), month(t.occurredAt), day(t.occurredAt),
                    hour(t.occurredAt), minute(t.occurredAt)
           """)
    List<ErrorMinuteCount> aggregatePerMinuteByType(
            @Param("errorType") String errorType,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to);

    /**
     * 보존 기간이 지난 행의 id를 오래된 순으로 가져온다. 배치 삭제용
     */
    @Query("SELECT t.id FROM ErrorEvent t WHERE t.occurredAt < :cutoff ORDER BY t.id")
    List<Long> findIdsOccurredBefore(@Param("cutoff") LocalDateTime cutoff, Pageable pageable);
}
