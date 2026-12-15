package com.forge.common.web;

import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/** WebFlux 栈的请求关联信息过滤器。 */
public class RequestContextWebFilter implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String requestId = RequestContextHolder.resolveRequestId(
                request.getHeaders().getFirst(RequestContextHolder.REQUEST_ID_HEADER));
        String traceId = RequestContextHolder.traceIdFromTraceparent(
                request.getHeaders().getFirst(RequestContextHolder.TRACEPARENT_HEADER));
        RequestContextHolder.set(requestId, traceId);
        exchange.getResponse().getHeaders().set(RequestContextHolder.REQUEST_ID_HEADER, requestId);
        return chain.filter(exchange).doFinally(signal -> RequestContextHolder.clear());
    }
}
