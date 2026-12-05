package com.example.rag.ingest_static;

import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.sql.DataSource;

@SpringBootTest
class IngestStaticApplicationTests {

	@MockitoBean
	private DataSource dataSource;

	@MockitoBean
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private VectorStore vectorStore;

	@Test
	void contextLoads() {
	}
}