package com.example.rag.retrieval_pre.service;

import com.example.rag.retrieval_pre.config.AcronymExpansionProperties;
import com.example.rag.retrieval_pre.dto.ExpandedQueryResult;
import com.example.rag.retrieval_pre.dto.ExpansionDictionaryResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AcronymExpansionService {

    private static final Logger log = LoggerFactory.getLogger(AcronymExpansionService.class);

    private record CompiledEntry(
            String term,
            List<String> expansions,
            Pattern termPattern,
            List<Pattern> expansionPatterns
    ) {
    }

    private record MatchSpan(
            int start,
            int end,
            String matchedText,
            String canonicalTerm,
            String expansionText
    ) {
    }

    private final AcronymExpansionProperties properties;
    private final Map<String, String> acronyms;
    private final Map<String, List<String>> synonyms;
    private final List<CompiledEntry> compiledEntries;

    public AcronymExpansionService(
            AcronymExpansionProperties properties,
            ResourceLoader resourceLoader
    ) {
        this.properties = properties;
        Map<String, String> loadedAcronyms = new LinkedHashMap<>();
        Map<String, List<String>> loadedSynonyms = new LinkedHashMap<>();

        loadDictionary(properties.getDictionaryLocation(), resourceLoader, loadedAcronyms, loadedSynonyms);

        this.acronyms = Map.copyOf(loadedAcronyms);
        Map<String, List<String>> immutableSynonyms = new LinkedHashMap<>();
        loadedSynonyms.forEach((key, val) -> immutableSynonyms.put(key, List.copyOf(val)));
        this.synonyms = Map.copyOf(immutableSynonyms);
        this.compiledEntries = compileEntries(this.acronyms, this.synonyms);

        log.info("Loaded expansion dictionary from '{}' [acronyms={}, synonyms={}, enabled={}]",
                properties.getDictionaryLocation(), this.acronyms.size(), this.synonyms.size(), properties.isEnabled());
    }

    /**
     * Expands acronyms and synonyms in the query by appending their full forms in parentheses
     * so downstream search uses both the acronym and the full form.
     * Respects Unicode word boundaries and passes through unchanged on zero matches.
     */
    public ExpandedQueryResult expand(String query) {
        if (query == null || query.isBlank()) {
            log.warn("Rejecting blank query during acronym expansion");
            throw new IllegalArgumentException("Query parameter 'query' must not be empty");
        }

        if (!properties.isEnabled() || compiledEntries.isEmpty()) {
            log.debug("Acronym expansion skipped [enabled={}, dictionaryEntries={}]",
                    properties.isEnabled(), compiledEntries.size());
            return new ExpandedQueryResult(query, query, Map.of(), false);
        }

        List<MatchSpan> matchedSpans = new ArrayList<>();
        for (CompiledEntry entry : compiledEntries) {
            Matcher matcher = entry.termPattern().matcher(query);
            while (matcher.find()) {
                int start = matcher.start();
                int end = matcher.end();
                if (overlapsExisting(matchedSpans, start, end)) {
                    continue;
                }

                List<String> missingExpansions = findMissingExpansions(query, entry);
                if (!missingExpansions.isEmpty()) {
                    String expansionText = String.join(", ", missingExpansions);
                    matchedSpans.add(new MatchSpan(start, end, matcher.group(), entry.term(), expansionText));
                }
                // Expand each distinct dictionary term at most once per query
                break;
            }
        }

        if (matchedSpans.isEmpty()) {
            log.info("No acronym or synonym matches found; passing query through unchanged [query='{}']", query);
            return new ExpandedQueryResult(query, query, Map.of(), false);
        }

        matchedSpans.sort(Comparator.comparingInt(MatchSpan::start));

        StringBuilder expanded = new StringBuilder(query.length() + matchedSpans.size() * 32);
        Map<String, String> appliedExpansions = new LinkedHashMap<>();
        int cursor = 0;

        for (MatchSpan span : matchedSpans) {
            expanded.append(query, cursor, span.end());
            expanded.append(" (").append(span.expansionText()).append(")");
            appliedExpansions.put(span.canonicalTerm(), span.expansionText());
            cursor = span.end();
        }
        expanded.append(query, cursor, query.length());

        String expandedQuery = expanded.toString();
        log.info("Expanded query [originalQuery='{}', expandedQuery='{}', appliedExpansions={}]",
                query, expandedQuery, appliedExpansions);

        return new ExpandedQueryResult(query, expandedQuery, appliedExpansions, true);
    }

    public ExpansionDictionaryResponse getDictionary() {
        return new ExpansionDictionaryResponse(
                properties.getDictionaryLocation(),
                properties.isEnabled(),
                acronyms,
                synonyms
        );
    }

    private static List<String> findMissingExpansions(String query, CompiledEntry entry) {
        List<String> missing = new ArrayList<>();
        for (int i = 0; i < entry.expansions().size(); i++) {
            Pattern expansionPattern = entry.expansionPatterns().get(i);
            if (!expansionPattern.matcher(query).find()) {
                missing.add(entry.expansions().get(i));
            }
        }
        return missing;
    }

    private static boolean overlapsExisting(List<MatchSpan> existingSpans, int start, int end) {
        for (MatchSpan span : existingSpans) {
            if (start < span.end() && end > span.start()) {
                return true;
            }
        }
        return false;
    }

    private static List<CompiledEntry> compileEntries(
            Map<String, String> acronyms,
            Map<String, List<String>> synonyms
    ) {
        Map<String, List<String>> merged = new LinkedHashMap<>();
        acronyms.forEach((term, fullForm) -> merged.put(term, List.of(fullForm)));
        synonyms.forEach((term, synList) -> merged.merge(term, synList, (existing, added) -> {
            List<String> combined = new ArrayList<>(existing);
            for (String item : added) {
                if (combined.stream().noneMatch(e -> e.equalsIgnoreCase(item))) {
                    combined.add(item);
                }
            }
            return List.copyOf(combined);
        }));

        List<CompiledEntry> entries = new ArrayList<>();
        merged.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<String, List<String>> e) -> e.getKey().length()).reversed())
                .forEach(entry -> {
                    String term = entry.getKey();
                    List<String> expansions = entry.getValue();
                    Pattern termPattern = buildWordBoundaryPattern(term);
                    List<Pattern> expansionPatterns = expansions.stream()
                            .map(AcronymExpansionService::buildWordBoundaryPattern)
                            .toList();
                    entries.add(new CompiledEntry(term, expansions, termPattern, expansionPatterns));
                });

        return List.copyOf(entries);
    }

    private static Pattern buildWordBoundaryPattern(String phrase) {
        return Pattern.compile(
                "(?<![\\p{L}\\p{N}_])" + Pattern.quote(phrase) + "(?![\\p{L}\\p{N}_])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
        );
    }

    @SuppressWarnings("unchecked")
    private void loadDictionary(
            String location,
            ResourceLoader resourceLoader,
            Map<String, String> acronymsOut,
            Map<String, List<String>> synonymsOut
    ) {
        if (location == null || location.isBlank()) {
            log.error("Acronym dictionary location must not be blank");
            throw new IllegalStateException("Acronym dictionary location must not be blank");
        }

        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            log.error("Acronym dictionary resource does not exist: '{}'", location);
            throw new IllegalStateException("Acronym dictionary resource not found: " + location);
        }

        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        Object raw;
        try (InputStream inputStream = resource.getInputStream()) {
            raw = yaml.load(inputStream);
        } catch (IOException | YAMLException ex) {
            log.error("Failed to read or parse acronym dictionary '{}': {}", location, ex.getMessage());
            throw new IllegalStateException("Failed to load acronym dictionary from " + location, ex);
        }

        if (raw == null) {
            log.warn("Acronym dictionary '{}' is empty; expansion will operate in passthrough mode", location);
            return;
        }
        if (!(raw instanceof Map<?, ?> rootMap)) {
            log.error("Acronym dictionary '{}' must be a YAML mapping at the root", location);
            throw new IllegalStateException("Invalid acronym dictionary format in " + location);
        }

        boolean structured = rootMap.containsKey("acronyms") || rootMap.containsKey("synonyms");
        if (structured) {
            Object rawAcronyms = rootMap.get("acronyms");
            if (rawAcronyms != null) {
                parseAcronymMap(rawAcronyms, location, acronymsOut);
            }
            Object rawSynonyms = rootMap.get("synonyms");
            if (rawSynonyms != null) {
                parseSynonymMap(rawSynonyms, location, synonymsOut);
            }
        } else {
            parseAcronymMap(rootMap, location, acronymsOut);
        }
    }

    private void parseAcronymMap(Object section, String location, Map<String, String> out) {
        if (!(section instanceof Map<?, ?> map)) {
            throw new IllegalStateException("Section 'acronyms' must be a YAML map in " + location);
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String key = entry.getKey().toString().trim();
            String value = entry.getValue().toString().trim();
            if (!key.isEmpty() && !value.isEmpty()) {
                out.put(key, value);
            }
        }
    }

    private void parseSynonymMap(Object section, String location, Map<String, List<String>> out) {
        if (!(section instanceof Map<?, ?> map)) {
            throw new IllegalStateException("Section 'synonyms' must be a YAML map in " + location);
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String key = entry.getKey().toString().trim();
            if (key.isEmpty()) {
                continue;
            }
            List<String> values = new ArrayList<>();
            if (entry.getValue() instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null) {
                        String trimmed = item.toString().trim();
                        if (!trimmed.isEmpty()) {
                            values.add(trimmed);
                        }
                    }
                }
            } else {
                String trimmed = entry.getValue().toString().trim();
                if (!trimmed.isEmpty()) {
                    values.add(trimmed);
                }
            }
            if (!values.isEmpty()) {
                out.put(key, values);
            }
        }
    }
}
