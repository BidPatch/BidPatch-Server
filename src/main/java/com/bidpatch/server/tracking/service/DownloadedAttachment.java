package com.bidpatch.server.tracking.service;

import org.springframework.core.io.Resource;

public record DownloadedAttachment(String fileName, Resource resource) {}
