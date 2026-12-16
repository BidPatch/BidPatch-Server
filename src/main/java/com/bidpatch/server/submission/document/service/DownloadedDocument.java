package com.bidpatch.server.submission.document.service;

import org.springframework.core.io.Resource;

public record DownloadedDocument(String fileName, Resource resource) {}
