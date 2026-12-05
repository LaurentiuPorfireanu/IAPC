package com.example.rag.retrieval_pre.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.rag.retrieval_pre.config.QueryNormalizationProperties;
import com.example.rag.retrieval_pre.dto.NormalizedQueryResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryNormalizationServiceTest {

    private QueryNormalizationService service;

    @BeforeEach
    void setUp() {
        QueryNormalizationProperties properties = new QueryNormalizationProperties();
        properties.setEnabled(true);
        properties.setMaxQueryLength(2000);
        service = new QueryNormalizationService(properties);
    }

    /**
     * Table of 18 domain-agnostic test cases covering polite prefix stripping,
     * trailing question-mark trimming, whitespace normalization, and passthrough preservation.
     */
    static Stream<Arguments> normalizationTableCases() {
        return Stream.of(
                Arguments.of(
                        "Please tell me the retention policy?",
                        "the retention policy"
                ),
                Arguments.of(
                        "Could you please explain audit logging???",
                        "audit logging"
                ),
                Arguments.of(
                        "Would you mind telling me how access control works?",
                        "how access control works"
                ),
                Arguments.of(
                        "Can you show me the security checklist?",
                        "the security checklist"
                ),
                Arguments.of(
                        "Hi, could you help me find the compliance report?",
                        "the compliance report"
                ),
                Arguments.of(
                        "Hello! Please let me know the escalation procedure??",
                        "the escalation procedure"
                ),
                Arguments.of(
                        "Good morning, I would like to know the review cycle?",
                        "the review cycle"
                ),
                Arguments.of(
                        "I'd like to know about data encryption standards?",
                        "data encryption standards"
                ),
                Arguments.of(
                        "Hey there, can you provide the vendor guidelines???",
                        "the vendor guidelines"
                ),
                Arguments.of(
                        "Excuse me, may I ask what the SLA threshold is?",
                        "what the SLA threshold is"
                ),
                Arguments.of(
                        "Kindly send me the audit trail format?",
                        "the audit trail format"
                ),
                Arguments.of(
                        "What are the backup rules? ? ?",
                        "What are the backup rules"
                ),
                Arguments.of(
                        "   Multiple   spaces   and\ttabs\npolicy?   ",
                        "Multiple spaces and tabs policy"
                ),
                Arguments.of(
                        "data retention policy, please?",
                        "data retention policy"
                ),
                Arguments.of(
                        "audit logging rules, thank you???",
                        "audit logging rules"
                ),
                Arguments.of(
                        "Hi, please could you tell me what the incident SLA is, thanks??",
                        "what the incident SLA is"
                ),
                Arguments.of(
                        "pleasant working environment standards?",
                        "pleasant working environment standards"
                ),
                Arguments.of(
                        "Is MFA required? (see section 3)??",
                        "Is MFA required? (see section 3)"
                ),
                Arguments.of(
                        "Standard clean query without punctuation",
                        "Standard clean query without punctuation"
                )
        );
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" -> \"{1}\"")
    @MethodSource("normalizationTableCases")
    void normalize_TableOfPolitePrefixesAndQuestionMarks_StripsAndIsIdempotent(
            String rawInput,
            String expectedNormalized
    ) {
        NormalizedQueryResult firstPass = service.normalize(rawInput);

        assertEquals(rawInput, firstPass.originalQuery());
        assertEquals(expectedNormalized, firstPass.normalizedQuery());

        // Idempotency guarantee: f(f(x)) == f(x) with no further rule changes
        NormalizedQueryResult secondPass = service.normalize(firstPass.normalizedQuery());
        assertEquals(expectedNormalized, secondPass.normalizedQuery());
        assertTrue(secondPass.appliedRules().isEmpty(),
                "Second pass should apply zero rules for idempotent normalization");
    }

    @Test
    void normalize_AdversarialReDoSInputs_FinishWithinStrictTimeLimit() {
        QueryNormalizationProperties largeLimitProps = new QueryNormalizationProperties();
        largeLimitProps.setEnabled(true);
        largeLimitProps.setMaxQueryLength(200_000);
        QueryNormalizationService redosService = new QueryNormalizationService(largeLimitProps);

        List<String> adversarialInputs = List.of(
                " ".repeat(60_000) + "audit policy" + " ".repeat(60_000),
                "audit policy " + "?".repeat(60_000) + " end",
                "audit policy" + "?".repeat(60_000),
                "could you ".repeat(10_000) + "explain audit policy?",
                "please ".repeat(10_000) + "retention policy" + ", please".repeat(10_000) + "???"
        );

        assertTimeoutPreemptively(Duration.ofMillis(500), () -> {
            for (String adversarial : adversarialInputs) {
                NormalizedQueryResult result = redosService.normalize(adversarial);
                assertFalse(result.normalizedQuery().isBlank());
            }
        });
    }

    @Test
    void normalize_PreservesOriginalQueryInApplicationLogs() {
        Logger logger = (Logger) LoggerFactory.getLogger(QueryNormalizationService.class);
        ListAppender<ILoggingEvent> listAppender = new ListAppender<>();
        listAppender.start();
        logger.addAppender(listAppender);

        String originalQuery = "  Hi, please could you tell me what the audit retention period is???  ";
        try {
            NormalizedQueryResult result = service.normalize(originalQuery);
            assertEquals("what the audit retention period is", result.normalizedQuery());

            boolean foundOriginalInLogs = listAppender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .anyMatch(msg -> msg.contains("originalQuery='" + originalQuery + "'")
                            && msg.contains("normalizedQuery='what the audit retention period is'"));

            assertTrue(foundOriginalInLogs,
                    "Expected original unmodified query to be preserved in INFO logs");
        } finally {
            logger.detachAppender(listAppender);
        }
    }

    @Test
    void getOrderedRuleNames_ReturnsDeterministicOrderedRules() {
        List<String> rules = service.getOrderedRuleNames();

        assertFalse(rules.isEmpty());
        assertEquals("collapse-whitespace", rules.get(0));
        assertTrue(rules.contains("trim-trailing-question-marks"));
        assertTrue(rules.contains("strip-please-prefix"));
        assertTrue(rules.contains("strip-modal-request-prefix"));
    }

    @Test
    void normalize_WhenDisabled_PassesThroughTrimmedQuery() {
        QueryNormalizationProperties disabledProps = new QueryNormalizationProperties();
        disabledProps.setEnabled(false);
        QueryNormalizationService disabledService = new QueryNormalizationService(disabledProps);

        NormalizedQueryResult result = disabledService.normalize("  Please tell me the policy?  ");
        assertEquals("  Please tell me the policy?  ", result.originalQuery());
        assertEquals("Please tell me the policy?", result.normalizedQuery());
        assertTrue(result.appliedRules().isEmpty());
    }

    @Test
    void normalize_BlankOrNullQuery_ThrowsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> service.normalize(null));
        assertThrows(IllegalArgumentException.class, () -> service.normalize(""));
        assertThrows(IllegalArgumentException.class, () -> service.normalize("   \t\n  "));
    }

    @Test
    void normalize_QueryEmptyAfterStrippingPolitePrefixesAndQuestionMarks_ThrowsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> service.normalize("???"));
        assertThrows(IllegalArgumentException.class, () -> service.normalize("Please???"));
        assertThrows(IllegalArgumentException.class, () -> service.normalize("Hi, could you please tell me???"));
    }

    @Test
    void normalize_ExceedingMaxLengthOrDisallowedControlChars_ThrowsIllegalArgumentException() {
        String oversized = "a".repeat(2001);
        assertThrows(IllegalArgumentException.class, () -> service.normalize(oversized));

        String withNullByte = "audit policy\u0000injected";
        assertThrows(IllegalArgumentException.class, () -> service.normalize(withNullByte));
    }
}
