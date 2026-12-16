package com.ghyinc.finance.global.filter;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 두 필터가 같은 형식의 429 응답을 내리도록 공유한다
 */
@Component
public class RateLimiterResponseWriter {
    private static final String BODY =
            "{\"error\":\"Too Many Requests\",\"message\":\"요청이 너무 많습니다. 잠시 후 다시 시도해주세요.\"}";

    public void write(HttpServletResponse response, long nanosToWaitForRefill) throws IOException {
        long retryAfterSeconds = Math.max(1, (nanosToWaitForRefill + 999_999_999L) / 1_000_000_000L);

        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(BODY);
    }
}
