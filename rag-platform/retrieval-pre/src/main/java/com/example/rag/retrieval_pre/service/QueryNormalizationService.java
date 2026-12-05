package com.example.rag.retrieval_pre.service;

import com.example.rag.retrieval_pre.config.QueryNormalizationProperties;
import com.example.rag.retrieval_pre.dto.NormalizedQueryResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class QueryNormalizationService {

    private static final Logger log = LoggerFactory.getLogger(QueryNormalizationService.class);

    public record NormalizationRule(String name, Pattern pattern) {
    }

    /**
     * All regex rules are precompiled once at class loading time and designed to be strictly linear O(n)
     * (ReDoS-safe): anchored with ^ or guarded by negative lookbehind, using possessive quantifiers only.
     */
    private static final Pattern COLLAPSE_WHITESPACE_PATTERN =
            Pattern.compile("[\\t\\r\\n\\f ]++");

    private static final Pattern TRAILING_QUESTION_MARKS_PATTERN =
            Pattern.compile("(?<![?\\s])[?\\s]++$");

    private static final Pattern TRAILING_POLITE_SUFFIX_PATTERN =
            Pattern.compile("(?i)(?:,\\s?+|(?<!\\s)\\s)(?:please|kindly|thank\\s++you|thanks)[!.]*+$");

    private static final List<NormalizationRule> ORDERED_LEADING_PREFIX_RULES = List.of(
            new NormalizationRule(
                    "strip-greeting-prefix",
                    Pattern.compile("^(?i)(?:hi|hello|hey(?:\\s++there)?+|good\\s++(?:morning|afternoon|evening))[,!.:;]*+(?:\\s++|$)")
            ),
            new NormalizationRule(
                    "strip-excuse-prefix",
                    Pattern.compile("^(?i)(?:excuse\\s++me|pardon\\s++me|sorry\\s++to\\s++bother\\s++you)[,!.:;]*+(?:\\s++|$)")
            ),
            new NormalizationRule(
                    "strip-please-prefix",
                    Pattern.compile("^(?i)(?:please|kindly)[,!.:;]*+(?:\\s++|$)")
            ),
            new NormalizationRule(
                    "strip-modal-request-prefix",
                    Pattern.compile("^(?i)(?:could|would|can)\\s++you\\s++(?:(?:please|kindly)\\s++)?+(?:mind\\s++)?+(?:(?:telling|tell|show|give|send)\\s++me|(?:help\\s++me\\s++)?+(?:find|understand|locate|check)|explain(?:\\s++to\\s++me)?+|provide|let\\s++me\\s++know)(?:\\s++about)?+[,:;]*+(?:\\s++|$)")
            ),
            new NormalizationRule(
                    "strip-modal-bare-prefix",
                    Pattern.compile("^(?i)(?:could|would|can)\\s++you(?:\\s++(?:please|kindly))?+[,:;]*+(?:\\s++|$)")
            ),
            new NormalizationRule(
                    "strip-want-to-know-prefix",
                    Pattern.compile("^(?i)(?:i\\s++would\\s++like|i'd\\s++like|i\\s++want|i\\s++need)\\s++to\\s++know(?:\\s++about)?+[,:;]*+(?:\\s++|$)")
            ),
            new NormalizationRule(
                    "strip-polite-verb-prefix",
                    Pattern.compile("^(?i)(?:tell\\s++me|let\\s++me\\s++know|may\\s++i\\s++ask|explain(?:\\s++to\\s++me)?+|show\\s++me|send\\s++me|give\\s++me)(?:\\s++about)?+[,:;]*+(?:\\s++|$)")
            )
    );

    private static final List<NormalizationRule> ORDERED_TRAILING_RULES = List.of(
            new NormalizationRule("trim-trailing-question-marks", TRAILING_QUESTION_MARKS_PATTERN),
            new NormalizationRule("strip-trailing-polite-suffix", TRAILING_POLITE_SUFFIX_PATTERN)
    );

    private final QueryNormalizationProperties properties;

    public QueryNormalizationService(QueryNormalizationProperties properties) {
        this.properties = properties;
    }

    /**
     * Normalizes a raw user query using ordered, precompiled, ReDoS-safe, idempotent rules.
     * Always preserves the original query in application logs.
     */
    public NormalizedQueryResult normalize(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            log.warn("Rejecting blank query during normalization");
            throw new IllegalArgumentException("Query parameter 'query' must not be empty");
        }
        if (rawQuery.length() > properties.getMaxQueryLength()) {
            log.warn("Rejecting oversized query [length={}, maxAllowed={}]",
                    rawQuery.length(), properties.getMaxQueryLength());
            throw new IllegalArgumentException(
                    "Query exceeds maximum allowed length of " + properties.getMaxQueryLength() + " characters");
        }
        validateControlCharacters(rawQuery);

        if (!properties.isEnabled()) {
            String trimmed = rawQuery.trim();
            log.info("Query normalization disabled; passing through [originalQuery='{}', normalizedQuery='{}']",
                    rawQuery, trimmed);
            return new NormalizedQueryResult(rawQuery, trimmed, List.of());
        }

        Set<String> appliedRules = new LinkedHashSet<>();

        // Step 1: Trim and collapse whitespace runs (single linear O(n) pass)
        String working = COLLAPSE_WHITESPACE_PATTERN.matcher(rawQuery).replaceAll(" ").trim();
        if (!working.equals(rawQuery)) {
            appliedRules.add("collapse-whitespace");
        }

        // Step 2: Strip trailing question marks and polite suffixes (linear O(n), idempotent fixed-point)
        working = stripTrailingRules(working, appliedRules);

        // Step 3: Strip leading polite prefixes via advancing region cursor (zero intermediate copies, O(n))
        working = stripLeadingPrefixes(working, appliedRules);

        // Step 4: Final trailing question-mark cleanup in case prefix stripping exposed leading/trailing whitespace
        working = stripTrailingRules(working.trim(), appliedRules);

        if (working.isBlank()) {
            log.warn("Query became empty after normalization [originalQuery='{}', appliedRules={}]",
                    rawQuery, appliedRules);
            throw new IllegalArgumentException("Query contains no searchable terms after normalization");
        }

        List<String> rulesList = List.copyOf(appliedRules);
        log.info("Query normalized [originalQuery='{}', normalizedQuery='{}', appliedRules={}]",
                rawQuery, working, rulesList);

        return new NormalizedQueryResult(rawQuery, working, rulesList);
    }

    public List<String> getOrderedRuleNames() {
        List<String> names = new ArrayList<>();
        names.add("collapse-whitespace");
        ORDERED_TRAILING_RULES.forEach(rule -> names.add(rule.name()));
        ORDERED_LEADING_PREFIX_RULES.forEach(rule -> names.add(rule.name()));
        return List.copyOf(names);
    }

    private String stripLeadingPrefixes(String input, Set<String> appliedRules) {
        int start = 0;
        int length = input.length();
        boolean matchedAny;
        do {
            matchedAny = false;
            for (NormalizationRule rule : ORDERED_LEADING_PREFIX_RULES) {
                if (start >= length) {
                    break;
                }
                Matcher matcher = rule.pattern().matcher(input);
                matcher.region(start, length);
                if (matcher.lookingAt() && matcher.end() > start) {
                    start = matcher.end();
                    appliedRules.add(rule.name());
                    matchedAny = true;
                }
            }
        } while (matchedAny && start < length);

        return start == 0 ? input : input.substring(start);
    }

    private static final int TRAILING_SUFFIX_LOOKBACK_WINDOW = 32;

    private String stripTrailingRules(String input, Set<String> appliedRules) {
        int end = input.length();
        boolean matchedAny;
        do {
            matchedAny = false;
            for (NormalizationRule rule : ORDERED_TRAILING_RULES) {
                if (end <= 0) {
                    break;
                }
                int regionStart;
                if (rule.pattern() == TRAILING_QUESTION_MARKS_PATTERN) {
                    char lastChar = input.charAt(end - 1);
                    if (lastChar != '?' && !Character.isWhitespace(lastChar)) {
                        continue;
                    }
                    regionStart = findTrailingQuestionRunStart(input, end);
                } else {
                    regionStart = Math.max(0, end - TRAILING_SUFFIX_LOOKBACK_WINDOW);
                }
                Matcher matcher = rule.pattern().matcher(input);
                matcher.region(regionStart, end);
                matcher.useTransparentBounds(true);
                matcher.useAnchoringBounds(true);
                if (matcher.find() && matcher.start() < end) {
                    end = matcher.start();
                    appliedRules.add(rule.name());
                    matchedAny = true;
                }
            }
        } while (matchedAny && end > 0);

        return end == input.length() ? input : input.substring(0, end);
    }

    private int findTrailingQuestionRunStart(String input, int end) {
        int idx = end;
        while (idx > 0) {
            char ch = input.charAt(idx - 1);
            if (ch == '?' || Character.isWhitespace(ch)) {
                idx--;
            } else {
                break;
            }
        }
        return idx;
    }

    private void validateControlCharacters(String rawQuery) {
        for (int i = 0; i < rawQuery.length(); i++) {
            char ch = rawQuery.charAt(i);
            boolean allowedWhitespace = (ch == '\t' || ch == '\r' || ch == '\n');
            if ((ch < 0x20 && !allowedWhitespace) || ch == 0x7F) {
                log.warn("Rejecting query containing disallowed control character at index {}", i);
                throw new IllegalArgumentException("Query contains disallowed control characters");
            }
        }
    }
}
