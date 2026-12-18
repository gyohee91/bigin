package com.ghyinc.finance.domain.loan.fixture;

import com.ghyinc.finance.domain.loan.entity.LoanLimitInquiry;
import com.ghyinc.finance.domain.loan.enums.InquiryStatus;
import com.ghyinc.finance.domain.loan.enums.JobType;
import com.ghyinc.finance.domain.loan.enums.LoanType;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 테스트 전용. 프로덕션 엔티티는 팩토리로만 만들 수 있으므로,
 * 테스트에서 임의 상태·Id의 엔티티가 필요할 때 이전 빌더와 같은 사용법으로 제공한다.
 */
public class LoanLimitInquiryFixture {
    private LoanLimitInquiryFixture() {}

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private Long id;
        private String inquiryNo;
        private Long userId;
        private String name;
        private String ci;
        private JobType jobType;
        private String jobName;
        private LoanType loanType;
        private InquiryStatus status = InquiryStatus.PENDING;   // 이전 @Builder.Default 와 동일
        private String dedupKey;

        public Builder id(Long id) { this.id = id; return this; }
        public Builder inquiryNo(String inquiryNo) { this.inquiryNo = inquiryNo; return this; }
        public Builder userId(Long userId) { this.userId = userId; return this; }
        public Builder name(String name) { this.name = name; return this; }
        public Builder ci(String ci) { this.ci = ci; return this; }
        public Builder jobType(JobType jobType) { this.jobType = jobType; return this; }
        public Builder jobName(String jobName) { this.jobName = jobName; return this; }
        public Builder loanType(LoanType loanType) { this.loanType = loanType; return this; }
        public Builder status(InquiryStatus status) { this.status = status; return this; }
        public Builder dedupKey(String dedupKey) { this.dedupKey = dedupKey; return this; }

        public LoanLimitInquiry build() {
            LoanLimitInquiry inquiry = LoanLimitInquiry.accept(inquiryNo, userId, loanType, dedupKey);
            ReflectionTestUtils.setField(inquiry, "status", status);
            if (id != null) ReflectionTestUtils.setField(inquiry, "id", id);
            if (name != null) ReflectionTestUtils.setField(inquiry, "name", name);
            if (ci != null) ReflectionTestUtils.setField(inquiry, "ci", ci);
            if (jobType != null) ReflectionTestUtils.setField(inquiry, "jobType", jobType);
            if (jobName != null) ReflectionTestUtils.setField(inquiry, "jobName", jobName);
            return inquiry;
        }
    }
}
