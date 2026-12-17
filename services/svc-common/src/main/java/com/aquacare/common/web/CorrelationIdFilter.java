package com.aquacare.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet filter that enforces the AquaCare X-Correlation-ID contract across every HTTP request:
 * reuses an incoming valid X-Correlation-ID header or generates a UUID v4 when absent, attaches it
 * to SLF4J MDC for all log statements, echoes it in the HTTP response header, and logs request
 * completion.
 */
public class CorrelationIdFilter extends OncePerRequestFilter {

  private static final Logger LOGGER = LoggerFactory.getLogger(CorrelationIdFilter.class);
  private static final int MAX_CORRELATION_ID_LENGTH = 128;
  private static final Pattern SAFE_HEADER_PATTERN = Pattern.compile("^[\\x21-\\x7E]{1,128}$");

  @Override
  protected void doFilterInternal(
      final HttpServletRequest request,
      final HttpServletResponse response,
      final FilterChain filterChain)
      throws ServletException, IOException {
    final String correlationId = resolveCorrelationId(request.getHeader(CorrelationIdContext.HEADER_NAME));
    final long startNanos = System.nanoTime();

    MDC.put(CorrelationIdContext.MDC_KEY, correlationId);
    response.setHeader(CorrelationIdContext.HEADER_NAME, correlationId);
    try {
      filterChain.doFilter(request, response);
    } finally {
      final long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
      LOGGER.info(
          "HTTP {} {} -> {} ({} ms)",
          request.getMethod(),
          request.getRequestURI(),
          response.getStatus(),
          durationMs);
      MDC.remove(CorrelationIdContext.MDC_KEY);
    }
  }

  private String resolveCorrelationId(final String incomingHeader) {
    if (incomingHeader == null) {
      return UUID.randomUUID().toString();
    }
    final String trimmed = incomingHeader.trim();
    if (trimmed.isEmpty()
        || trimmed.length() > MAX_CORRELATION_ID_LENGTH
        || !SAFE_HEADER_PATTERN.matcher(trimmed).matches()) {
      return UUID.randomUUID().toString();
    }
    return trimmed;
  }
}
