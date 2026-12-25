package dev.fraud.decision;

import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Answers "why was this payment stopped?" from the audit record. Has no login: keep it on a private network. */
@RestController
class DecisionController {
    private final JdbcTemplate jdbc;

    DecisionController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping(value = "/decisions/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> one(@PathVariable String id) {
        return jdbc.queryForList("select to_jsonb(d)::text from decisions d where payment_id = ?", String.class, id)
                .stream().findFirst().map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }
}
