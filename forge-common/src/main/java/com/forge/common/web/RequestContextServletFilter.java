package com.forge.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/** Servlet 栈的请求关联信息过滤器。 */
public class RequestContextServletFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = RequestContextHolder.resolveRequestId(
                request.getHeader(RequestContextHolder.REQUEST_ID_HEADER));
        String traceId = RequestContextHolder.traceIdFromTraceparent(
                request.getHeader(RequestContextHolder.TRACEPARENT_HEADER));
        RequestContextHolder.set(requestId, traceId);
        response.setHeader(RequestContextHolder.REQUEST_ID_HEADER, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            RequestContextHolder.clear();
        }
    }
}
