package com.ghyinc.finance.domain.errormonitor.repository;

import com.ghyinc.finance.domain.errormonitor.entity.ErrorAlertHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ErrorAlertHistoryRepository extends JpaRepository<ErrorAlertHistory, Long> {
}
