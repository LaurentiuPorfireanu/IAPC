package com.example.rag.retrieval_pre.service;

import com.example.rag.retrieval_pre.config.AcronymExpansionProperties;
import com.example.rag.retrieval_pre.dto.ExpandedQueryResult;
import com.example.rag.retrieval_pre.dto.ExpansionDictionaryResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AcronymExpansionServiceTest {

    @TempDir
    Path tempDir;

    private AcronymExpansionService service;

    @BeforeEach
    void setUp() throws Exception {
        Path dictFile = tempDir.resolve("test-acronyms.yml");
        Files.writeString(dictFile, """
                acronyms:
                  MFA: "Multi-Factor Authentication"
                  RBAC: "Role-Based Access Control"
                  API: "Application Programming Interface"
                  SLA: "Service Level Agreement"
                  CAT: "Category"
                synonyms:
                  breach:
                    - "security incident"
                    - "unauthorized access"
                  retention:
                    - "data archiving"
                """);

        AcronymExpansionProperties props = new AcronymExpansionProperties();
        props.setEnabled(true);
        props.setDictionaryLocation(dictFile.toUri().toString());
        service = new AcronymExpansionService(props, new DefaultResourceLoader());
    }

    @Test
    void expand_AcronymsAndSynonyms_AppendsFullFormAndKeepsOriginalAcronym() {
        ExpandedQueryResult result = service.expand("MFA policy for RBAC breach handling");

        assertTrue(result.expanded());
        assertEquals("MFA policy for RBAC breach handling", result.originalQuery());
        assertEquals(
                "MFA (Multi-Factor Authentication) policy for RBAC (Role-Based Access Control) breach (security incident, unauthorized access) handling",
                result.expandedQuery()
        );
        assertEquals("Multi-Factor Authentication", result.appliedExpansions().get("MFA"));
        assertEquals("Role-Based Access Control", result.appliedExpansions().get("RBAC"));
        assertEquals("security incident, unauthorized access", result.appliedExpansions().get("breach"));
    }

    @Test
    void expand_RespectsWordBoundaries_DoesNotTriggerOnPartialMatchesInsideOtherWords() {
        String query = "capital catalog application sub_api api2 slalom mfast";
        ExpandedQueryResult result = service.expand(query);

        assertFalse(result.expanded());
        assertEquals(query, result.expandedQuery());
        assertTrue(result.appliedExpansions().isEmpty());
    }

    @Test
    void expand_PunctuationBoundariesAndCaseInsensitivity_TriggersCorrectly() {
        ExpandedQueryResult result = service.expand("Check (mfa) and api, plus SLA.");

        assertTrue(result.expanded());
        assertEquals(
                "Check (mfa (Multi-Factor Authentication)) and api (Application Programming Interface), plus SLA (Service Level Agreement).",
                result.expandedQuery()
        );
    }

    @Test
    void expand_ZeroMatches_PassesOriginalQueryThroughWithNoException() {
        String query = "quarterly budget planning timeline";
        ExpandedQueryResult result = service.expand(query);

        assertFalse(result.expanded());
        assertEquals(query, result.originalQuery());
        assertEquals(query, result.expandedQuery());
        assertTrue(result.appliedExpansions().isEmpty());
    }

    @Test
    void expand_FullFormAlreadyPresentOrRepeatedAcronym_DoesNotDuplicateExpansion() {
        String alreadyExpanded = "MFA (Multi-Factor Authentication) login rules";
        ExpandedQueryResult idempotent = service.expand(alreadyExpanded);
        assertFalse(idempotent.expanded());
        assertEquals(alreadyExpanded, idempotent.expandedQuery());

        ExpandedQueryResult repeated = service.expand("Compare MFA primary and MFA fallback");
        assertTrue(repeated.expanded());
        assertEquals("Compare MFA (Multi-Factor Authentication) primary and MFA fallback", repeated.expandedQuery());
    }

    @Test
    void loadDictionary_ExternalEditableFileReflectsEditsAndFlatYamlFormat() throws Exception {
        Path flatDict = tempDir.resolve("custom-flat.yml");
        Files.writeString(flatDict, """
                SSO: "Single Sign-On"
                JWT: "JSON Web Token"
                """);

        AcronymExpansionProperties props = new AcronymExpansionProperties();
        props.setEnabled(true);
        props.setDictionaryLocation(flatDict.toUri().toString());
        AcronymExpansionService customService = new AcronymExpansionService(props, new DefaultResourceLoader());

        ExpandedQueryResult result = customService.expand("Configure SSO with JWT");
        assertTrue(result.expanded());
        assertEquals("Configure SSO (Single Sign-On) with JWT (JSON Web Token)", result.expandedQuery());

        ExpansionDictionaryResponse dict = customService.getDictionary();
        assertEquals("Single Sign-On", dict.acronyms().get("SSO"));
        assertEquals("JSON Web Token", dict.acronyms().get("JWT"));
    }

    @Test
    void expand_WhenDisabledOrEmptyDictionary_PassesThroughUnchanged() throws Exception {
        Path emptyDict = tempDir.resolve("empty.yml");
        Files.writeString(emptyDict, "");

        AcronymExpansionProperties emptyProps = new AcronymExpansionProperties();
        emptyProps.setEnabled(true);
        emptyProps.setDictionaryLocation(emptyDict.toUri().toString());
        AcronymExpansionService emptyService = new AcronymExpansionService(emptyProps, new DefaultResourceLoader());

        ExpandedQueryResult emptyResult = emptyService.expand("MFA policy");
        assertFalse(emptyResult.expanded());
        assertEquals("MFA policy", emptyResult.expandedQuery());

        AcronymExpansionProperties disabledProps = new AcronymExpansionProperties();
        disabledProps.setEnabled(false);
        disabledProps.setDictionaryLocation(tempDir.resolve("test-acronyms.yml").toUri().toString());
        AcronymExpansionService disabledService = new AcronymExpansionService(disabledProps, new DefaultResourceLoader());

        ExpandedQueryResult disabledResult = disabledService.expand("MFA policy");
        assertFalse(disabledResult.expanded());
        assertEquals("MFA policy", disabledResult.expandedQuery());
    }

    @Test
    void expand_BlankOrNullQuery_ThrowsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> service.expand(null));
        assertThrows(IllegalArgumentException.class, () -> service.expand("   "));
    }

    @Test
    void loadDictionary_MissingOrMalformedFile_ThrowsIllegalStateException() throws Exception {
        AcronymExpansionProperties missingProps = new AcronymExpansionProperties();
        missingProps.setDictionaryLocation("file:" + tempDir.resolve("does-not-exist.yml"));
        assertThrows(IllegalStateException.class,
                () -> new AcronymExpansionService(missingProps, new DefaultResourceLoader()));

        Path invalidYaml = tempDir.resolve("malformed.yml");
        Files.writeString(invalidYaml, "acronyms: [unterminated");
        AcronymExpansionProperties malformedProps = new AcronymExpansionProperties();
        malformedProps.setDictionaryLocation(invalidYaml.toUri().toString());
        assertThrows(IllegalStateException.class,
                () -> new AcronymExpansionService(malformedProps, new DefaultResourceLoader()));
    }
}
