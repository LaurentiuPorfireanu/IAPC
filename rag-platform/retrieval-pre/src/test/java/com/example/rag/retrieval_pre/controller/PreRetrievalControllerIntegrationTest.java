package com.example.rag.retrieval_pre.controller;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PreRetrievalControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private VectorStore vectorStore;

    @MockitoBean
    private ChatModel chatModel;

    @Test
    void search_NullFilter_FallsThroughToStandardFlowAndReturns200() throws Exception {
        Document doc = new Document("chunk-1", "General compliance overview.", Map.of("doc_id", "doc-001", "page", 1));
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc));

        mockMvc.perform(get("/api/v1/retrieve/pre/search")
                        .param("query", "compliance overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.query").value("compliance overview"))
                .andExpect(jsonPath("$.filterApplied").value(false))
                .andExpect(jsonPath("$.appliedFilter").doesNotExist())
                .andExpect(jsonPath("$.resultCount").value(1))
                .andExpect(jsonPath("$.results[0].id").value("chunk-1"));

        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(captor.capture());
        assertNull(captor.getValue().getFilterExpression());
    }

    @Test
    void search_MultiVariableAndFilter_Returns200AndPassesTypedFilterExpression() throws Exception {
        Document doc = new Document("chunk-2", "Policy section 2.", Map.of("source", "handbook.pdf", "page", 3));
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc));

        mockMvc.perform(get("/api/v1/retrieve/pre/search")
                        .param("query", "retention rules")
                        .param("topK", "5")
                        .param("filter", "source:eq:handbook.pdf")
                        .param("filter", "page:gte:2")
                        .param("logic", "AND"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filterApplied").value(true))
                .andExpect(jsonPath("$.appliedFilter.rootOperator").value("AND"))
                .andExpect(jsonPath("$.appliedFilter.groups[0].conditions.length()").value(2))
                .andExpect(jsonPath("$.resultCount").value(1));

        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(captor.capture());
        Filter.Expression expr = captor.getValue().getFilterExpression();
        assertNotNull(expr);
        assertEquals(Filter.ExpressionType.AND, expr.type());
    }

    @Test
    void search_MultiVariableOrFilter_Returns200AndPassesOrExpression() throws Exception {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/retrieve/pre/search")
                        .param("query", "audit scope")
                        .param("filter", "doc_id:eq:doc-001")
                        .param("filter", "doc_id:eq:doc-002")
                        .param("logic", "OR"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filterApplied").value(true))
                .andExpect(jsonPath("$.appliedFilter.rootOperator").value("OR"));

        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(captor.capture());
        Filter.Expression expr = captor.getValue().getFilterExpression();
        assertNotNull(expr);
        assertEquals(Filter.ExpressionType.OR, expr.type());
    }

    @Test
    void search_CombinedAndOrFilterGroups_Returns200() throws Exception {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/retrieve/pre/search")
                        .param("query", "governance")
                        .param("filterGroup", "org_unit:eq:unit-a;page:gte:2")
                        .param("filterGroup", "org_unit:eq:unit-b;is_latest:eq:true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filterApplied").value(true))
                .andExpect(jsonPath("$.appliedFilter.rootOperator").value("OR"))
                .andExpect(jsonPath("$.appliedFilter.groups.length()").value(2));

        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(captor.capture());
        Filter.Expression expr = captor.getValue().getFilterExpression();
        assertNotNull(expr);
        assertEquals(Filter.ExpressionType.OR, expr.type());
    }

    @Test
    void search_InvalidMetadataField_Returns400ListingValidFields() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/search")
                        .param("query", "audit controls")
                        .param("filter", "secret_column:eq:admin"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Invalid Metadata Filter"))
                .andExpect(jsonPath("$.validFields", hasItem("doc_id")))
                .andExpect(jsonPath("$.validFields", hasItem("source")))
                .andExpect(jsonPath("$.validFields", hasItem("page")))
                .andExpect(jsonPath("$.validOperators", hasItem("eq")));

        verifyNoInteractions(vectorStore);
    }

    @Test
    void search_UnknownDirectUrlParameter_Returns400ListingValidFields() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/search")
                        .param("query", "audit controls")
                        .param("unapproved_field", "value"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.validFields", hasItem("doc_id")));

        verifyNoInteractions(vectorStore);
    }

    @Test
    void search_InvalidOperator_Returns400ListingValidOperatorsAndFields() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/search")
                        .param("query", "audit controls")
                        .param("filter", "doc_id:regex:.*"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.validFields", hasItem("doc_id")))
                .andExpect(jsonPath("$.validOperators", hasItem("eq")));

        verifyNoInteractions(vectorStore);
    }

    @Test
    void search_MissingQuery_Returns400() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/search"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        verifyNoInteractions(vectorStore);
    }

    @Test
    void getValidFilterSchema_ReturnsWhitelistedFieldsAndOperators() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/filters/metadata"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.validFields.doc_id").value("STRING"))
                .andExpect(jsonPath("$.validFields.page").value("INTEGER"))
                .andExpect(jsonPath("$.validFields.is_latest").value("BOOLEAN"))
                .andExpect(jsonPath("$.validOperators", hasItem("eq")))
                .andExpect(jsonPath("$.validLogicalOperators", hasItem("AND")))
                .andExpect(jsonPath("$.validLogicalOperators", hasItem("OR")));
    }

    @Test
    void search_PoliteQueryWithQuestionMarksAndAcronym_NormalizesAndExpandsBeforeVectorStore() throws Exception {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        String rawQuery = "Hi, please could you tell me the MFA policy rules???";
        String expectedNormalized = "the MFA policy rules";
        String expectedExpanded = "the MFA (Multi-Factor Authentication) policy rules";

        mockMvc.perform(get("/api/v1/retrieve/pre/search")
                        .param("query", rawQuery))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.originalQuery").value(rawQuery))
                .andExpect(jsonPath("$.normalizedQuery").value(expectedNormalized))
                .andExpect(jsonPath("$.expandedQuery").value(expectedExpanded))
                .andExpect(jsonPath("$.query").value(expectedExpanded))
                .andExpect(jsonPath("$.appliedExpansions.MFA").value("Multi-Factor Authentication"));

        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(captor.capture());
        assertEquals(expectedExpanded, captor.getValue().getQuery());
    }

    @Test
    void normalizeEndpoint_PoliteQuery_ReturnsNormalizedResult() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/normalize")
                        .param("query", "Could you please explain the backup policy???"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.originalQuery").value("Could you please explain the backup policy???"))
                .andExpect(jsonPath("$.normalizedQuery").value("the backup policy"))
                .andExpect(jsonPath("$.appliedRules", hasItem("trim-trailing-question-marks")))
                .andExpect(jsonPath("$.appliedRules", hasItem("strip-modal-request-prefix")));
    }

    @Test
    void normalizeEndpoint_OnlyPoliteFillerOrBlank_Returns400() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/normalize")
                        .param("query", "Please???"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(get("/api/v1/retrieve/pre/normalize"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        verifyNoInteractions(vectorStore);
    }

    @Test
    void expandEndpoint_AcronymMatch_AppendsFullFormKeepingAcronym() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/expand")
                        .param("query", "RBAC rules for API access"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expanded").value(true))
                .andExpect(jsonPath("$.expandedQuery")
                        .value("RBAC (Role-Based Access Control) rules for API (Application Programming Interface) access"))
                .andExpect(jsonPath("$.appliedExpansions.RBAC").value("Role-Based Access Control"))
                .andExpect(jsonPath("$.appliedExpansions.API").value("Application Programming Interface"));
    }

    @Test
    void expandEndpoint_WordBoundaryAndZeroMatches_PassesThroughUnchanged() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/expand")
                        .param("query", "capital chapter quarterly budget"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expanded").value(false))
                .andExpect(jsonPath("$.expandedQuery").value("capital chapter quarterly budget"));
    }

    @Test
    void expandEndpoint_BlankQuery_Returns400() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/expand"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void getExpansionDictionary_ReturnsLoadedExternalYamlEntries() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/expansions/dictionary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.acronyms.MFA").value("Multi-Factor Authentication"))
                .andExpect(jsonPath("$.acronyms.RBAC").value("Role-Based Access Control"));
    }

    @Test
    void multiQueryExpandEndpoint_ReturnsConfiguredVariantsAndMetrics() throws Exception {
        DefaultUsage usage = new DefaultUsage(40, 30, 70);
        ChatResponse response = new ChatResponse(
                List.of(new Generation(new AssistantMessage(
                        "1. data storage retention window\n2. record archiving policy\n3. compliance deletion timeline"))),
                ChatResponseMetadata.builder().usage(usage).build()
        );
        when(chatModel.call(any(Prompt.class))).thenReturn(response);

        mockMvc.perform(get("/api/v1/retrieve/pre/multi-query/expand")
                        .param("query", "log retention"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fallbackUsed").value(false))
                .andExpect(jsonPath("$.variants.length()").value(3))
                .andExpect(jsonPath("$.allQueries.length()").value(4))
                .andExpect(jsonPath("$.totalTokens").value(70));
    }

    @Test
    void multiQueryExpandEndpoint_WhenLlmFails_FallsBackToOriginalQuery() throws Exception {
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("Connection refused"));

        mockMvc.perform(get("/api/v1/retrieve/pre/multi-query/expand")
                        .param("query", "incident escalation"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fallbackUsed").value(true))
                .andExpect(jsonPath("$.fallbackReason").value("EXPANDER_ERROR"))
                .andExpect(jsonPath("$.allQueries.length()").value(1))
                .andExpect(jsonPath("$.allQueries[0]").value("incident escalation"));
    }

    @Test
    void search_WithMultiQueryVariants_FusesResultsViaRrf() throws Exception {
        ChatResponse llmResponse = new ChatResponse(
                List.of(new Generation(new AssistantMessage("archiving schedule\ndocument lifecycle"))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(25, 15, 40)).build()
        );
        when(chatModel.call(any(Prompt.class))).thenReturn(llmResponse);

        Document docA = new Document("doc-a", "Doc A", Map.of("doc_id", "doc-a"));
        Document docB = new Document("doc-b", "Doc B", Map.of("doc_id", "doc-b"));
        Document docC = new Document("doc-c", "Doc C", Map.of("doc_id", "doc-c"));

        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenAnswer(inv -> {
            SearchRequest req = inv.getArgument(0);
            if ("archiving schedule".equals(req.getQuery())) {
                return List.of(docB, docC);
            }
            if ("document lifecycle".equals(req.getQuery())) {
                return List.of(docB, docA);
            }
            return List.of(docA, docB);
        });

        mockMvc.perform(get("/api/v1/retrieve/pre/search")
                        .param("query", "storage duration")
                        .param("topK", "2")
                        .param("multiQuery", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fusionMethod").value("RRF"))
                .andExpect(jsonPath("$.multiQuery.fallbackUsed").value(false))
                .andExpect(jsonPath("$.results[0].id").value("doc-b"));
    }

    @Test
    void evaluateRecallEndpoint_ReportsBaselineVsMultiQueryRecallAtK() throws Exception {
        ChatResponse llmResponse = new ChatResponse(
                List.of(new Generation(new AssistantMessage("record archiving duration"))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(20, 10, 30)).build()
        );
        when(chatModel.call(any(Prompt.class))).thenReturn(llmResponse);

        Document doc1 = new Document("doc-1", "Log retention 1", Map.of("doc_id", "doc-1"));
        Document doc2 = new Document("doc-2", "Archiving duration 2", Map.of("doc_id", "doc-2"));
        Document noise = new Document("noise-1", "Unrelated", Map.of("doc_id", "noise-1"));

        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenAnswer(inv -> {
            SearchRequest req = inv.getArgument(0);
            if ("record archiving duration".equals(req.getQuery())) {
                return List.of(doc2, doc1);
            }
            return List.of(doc1, noise);
        });

        String payload = """
                {
                  "k": 2,
                  "cases": [
                    {
                      "query": "keep logs",
                      "relevantDocIds": ["doc-1", "doc-2"]
                    }
                  ]
                }
                """;

        mockMvc.perform(post("/api/v1/retrieve/pre/evaluate/recall")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.k").value(2))
                .andExpect(jsonPath("$.averageBaselineRecallAtK").value(0.5))
                .andExpect(jsonPath("$.averageMultiQueryRecallAtK").value(1.0))
                .andExpect(jsonPath("$.recallDelta").value(0.5));
    }

    @Test
    void multiQueryExpandEndpoint_BlankQuery_Returns400() throws Exception {
        mockMvc.perform(get("/api/v1/retrieve/pre/multi-query/expand"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }
}
