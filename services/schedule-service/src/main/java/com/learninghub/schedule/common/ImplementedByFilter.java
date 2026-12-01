package com.learninghub.schedule.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Every schedule-service endpoint is implemented (this replaced the stub's NotImplementedFilter).
 * Each API response still carries {@code X-Implemented-By}, which the front end shows as the
 * owner banner on the pages that use this service.
 */
@Component
public class ImplementedByFilter extends OncePerRequestFilter {
    static final String HEADER_VALUE = "schedule-service (Victoria Achom)";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String p = req.getRequestURI();
        return !p.startsWith("/api/") || p.contains("/v3/api-docs") || p.contains("/swagger-ui");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("X-Implemented-By", HEADER_VALUE);
        chain.doFilter(req, res);
    }
}
