package com.oak.dms.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pins down what we observed in the browser QA: an unauthorized caller who sends a MALFORMED body to a
 * {@code @Valid @RequestBody} endpoint gets 400, not 403.
 * <p>
 * Cause: standard Spring MVC ordering, not an authorization gap. {@code @PreAuthorize} (method security) is an AOP advice
 * around the controller METHOD; Spring MVC has to read and validate the body to build that method's arguments first, so a
 * body that fails binding or Bean Validation never reaches the method, and the advice, at all. What this test guarantees
 * is the security-relevant half: the operation does not run for malformed input, a well-formed unauthorized request is
 * always refused with 403, and an authorized one still works. No database, no application context.
 */
@SpringJUnitWebConfig(ValidationBeforeAuthorizationTest.Config.class)
class ValidationBeforeAuthorizationTest {

    static final AtomicInteger EXECUTED = new AtomicInteger();

    record Body(@NotBlank String name) {}

    @RestController
    static class Probe {
        @PostMapping("/probe")
        @PreAuthorize("hasAuthority('probe.write')")
        public String write(@Valid @RequestBody Body body) {
            EXECUTED.incrementAndGet();
            return "done";
        }
    }

    @RestControllerAdvice
    static class Advice {
        @ExceptionHandler(AccessDeniedException.class)
        org.springframework.http.ResponseEntity<String> denied() {
            return org.springframework.http.ResponseEntity.status(403).body("denied");
        }
    }

    @Configuration
    @EnableWebMvc
    @EnableMethodSecurity
    static class Config {
        @Bean Probe probe() { return new Probe(); }
        @Bean Advice advice() { return new Advice(); }
    }

    @Autowired WebApplicationContext context;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        EXECUTED.set(0);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void callerWith(String... authorities) {
        TestingAuthenticationToken token = new TestingAuthenticationToken("someone", "n/a", authorities);
        token.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(token);
    }

    @Test
    void well_formed_request_from_a_caller_without_the_permission_is_refused_with_403_and_never_runs() throws Exception {
        callerWith("something.else");
        mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isForbidden());
        assertThat(EXECUTED).hasValue(0);
    }

    @Test
    void invalid_body_from_a_caller_without_the_permission_is_a_400_validation_result_and_never_runs() throws Exception {
        callerWith("something.else");
        mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest());
        assertThat(EXECUTED).as("a malformed request must never execute the protected operation").hasValue(0);
    }

    @Test
    void the_same_requests_from_a_caller_with_the_permission_behave_normally() throws Exception {
        callerWith("probe.write");
        mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/probe").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest());
        assertThat(EXECUTED).hasValue(1);
    }
}
