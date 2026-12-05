package com.example.rag.ingest_dynamic.dto;

public record FetchedResource(String finalUrl, String contentType, byte[] body) {}