package com.example.rag.ingest_dynamic.controller;

import com.example.rag.ingest_dynamic.repository.VectorVersionRepository;
import com.example.rag.ingest_dynamic.service.HmacSignatureVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "spring.cloud.discovery.enabled=false",
        "app.ingest.automation.watcher.enabled=false",
        "app.ingest.automation.webhook.secret=integration-test-secret",
        "app.ingest.security.allowed-domains=docs.spring.io,raw.githubusercontent.com"
})
class DynamicIngestIntegrationTest {

    private static final String TEST_SECRET = "integration-test-secret";

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private HmacSignatureVerifier hmacSignatureVerifier;

    @MockitoBean
    private DataSource dataSource;

    @MockitoBean
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private VectorStore vectorStore;

    @MockitoBean
    private VectorVersionRepository versionRepository;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
    }

    @Test
    void internetEndpoint_EmptySources_Returns400() throws Exception {
        mockMvc.perform(post("/api/v1/ingest/dynamic/internet")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sources\":[]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void internetEndpoint_SsrfUrl_BlockedBySecurityPolicy() throws Exception {
        String payload = """
                {
                  "sources": [
                    {
                      "url": "http://169.254.169.254/latest/meta-data/",
                      "type": "WEB_PAGE",
                      "docId": "ssrf-int-test"
                    }
                  ]
                }
                """;

        mockMvc.perform(post("/api/v1/ingest/dynamic/internet")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeeded").value(0))
                .andExpect(jsonPath("$.failed").value(1))
                .andExpect(jsonPath("$.outcomes[0].success").value(false));
    }

    @Test
    void webhookEndpoint_InvalidSignature_Returns401() throws Exception {
        String body = """
                {"eventId":"int-evt-1","eventType":"DOCUMENT_DELETED","docId":"doc-int-1"}
                """;

        mockMvc.perform(post("/api/v1/ingest/dynamic/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Webhook-Signature", "sha256=deadbeef")
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value("UNAUTHORIZED"));
    }

    @Test
    void webhookEndpoint_ValidSignatureAndDuplicate_Returns202Then200() throws Exception {
        String body = """
                {"eventId":"int-evt-2","eventType":"DOCUMENT_DELETED","docId":"doc-int-1"}
                """;
        String sig = hmacSignatureVerifier.computeHexSignature(
                body.getBytes(StandardCharsets.UTF_8), TEST_SECRET);

        mockMvc.perform(post("/api/v1/ingest/dynamic/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Webhook-Signature", sig)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED"));

        mockMvc.perform(post("/api/v1/ingest/dynamic/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Webhook-Signature", sig)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DUPLICATE_IGNORED"));
    }

    @Test
    void asyncUploadEndpoint_ValidFile_Returns202AndInvalidFileReturns400() throws Exception {
        MockMultipartFile validFile = new MockMultipartFile(
                "file", "manual.txt", "text/plain",
                "Integration test document content.".getBytes(StandardCharsets.UTF_8)
        );

        mockMvc.perform(multipart("/api/v1/ingest/dynamic/upload")
                        .file(validFile)
                        .param("docId", "int-upload-1"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.docId").value("int-upload-1"))
                .andExpect(jsonPath("$.jobId").isNotEmpty());

        MockMultipartFile invalidFile = new MockMultipartFile(
                "file", "script.exe", "application/octet-stream", new byte[]{1, 2, 3}
        );

        mockMvc.perform(multipart("/api/v1/ingest/dynamic/upload").file(invalidFile))
                .andExpect(status().isBadRequest());
    }

    @Test
    void jobStatusEndpoint_UnknownJob_Returns404() throws Exception {
        mockMvc.perform(get("/api/v1/ingest/dynamic/jobs/non-existent-id"))
                .andExpect(status().isNotFound());
    }
}