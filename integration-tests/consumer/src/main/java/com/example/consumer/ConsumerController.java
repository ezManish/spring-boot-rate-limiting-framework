package com.example.consumer;

import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitKey;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class ConsumerController {

    @GetMapping("/orders")
    @RateLimit(requests = 5, window = "1m", algorithm = Algorithm.TOKEN_BUCKET, key = RateLimitKey.IP)
    public ResponseEntity<Map<String, String>> orders() {
        return ResponseEntity.ok(Map.of("endpoint", "orders", "algorithm", "TOKEN_BUCKET"));
    }

    @GetMapping("/search")
    @RateLimit(requests = 4, window = "1m", algorithm = Algorithm.GCRA, key = RateLimitKey.IP)
    public ResponseEntity<Map<String, String>> search() {
        return ResponseEntity.ok(Map.of("endpoint", "search", "algorithm", "GCRA"));
    }

    @PostMapping("/login")
    @RateLimitPolicy("login")
    public ResponseEntity<Map<String, String>> login() {
        return ResponseEntity.ok(Map.of("endpoint", "login", "status", "authenticated"));
    }

    @GetMapping("/public")
    @RateLimitPolicy("public-api")
    public ResponseEntity<Map<String, String>> publicApi() {
        return ResponseEntity.ok(Map.of("endpoint", "public", "status", "ok"));
    }
}
