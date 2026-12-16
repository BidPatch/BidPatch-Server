package com.bidpatch.server.submission.document.dto;

import org.springframework.core.io.Resource;

public record DownloadedDocument(String fileName, long sizeBytes, Resource resource) {}
