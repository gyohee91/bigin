package com.ghyinc.finance.domain.errormonitor.repository;

import com.ghyinc.finance.domain.errormonitor.entity.ErrorEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

@Repository
public interface ErrorEventRepository extends JpaRepository<ErrorEvent, Long> {
    long countByErrorTypeAndOccurredAtGreaterThanEqual(String errorType, LocalDateTime occurredAt);
}
