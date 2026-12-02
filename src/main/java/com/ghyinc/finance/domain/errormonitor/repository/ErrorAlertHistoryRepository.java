package com.ghyinc.finance.domain.errormonitor.repository;

import com.ghyinc.finance.domain.errormonitor.entity.ErrorAlertHistory;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface ErrorAlertHistoryRepository extends JpaRepository<ErrorAlertHistory, Long> {
    /**
     * 보존 기간이 지난 행의 id를 오래된 순으로 가져온다. 배치 삭제용
     */
    @Query("SELECT t.id FROM ErrorAlertHistory t WHERE t.createdAt < :cutoff ORDER BY t.id")
    List<Long> findIdsCreatedBefore(@Param("cutoff") LocalDateTime cutoff, Pageable pageable);
}
