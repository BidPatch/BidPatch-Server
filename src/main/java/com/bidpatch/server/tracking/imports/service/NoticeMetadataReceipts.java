package com.bidpatch.server.tracking.imports.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class NoticeMetadataReceipts {

	private final Path root;

	NoticeMetadataReceipts(@Value("${BIDPATCH_STORAGE_ROOT:./storage}") String root) {
		this.root = Path.of(root).toAbsolutePath().normalize();
	}

	Receipt save(String metadataJson) throws IOException {
		byte[] bytes = metadataJson.getBytes(StandardCharsets.UTF_8);
		String hash = sha256(bytes);
		String relative = "g2b-public/metadata/" + hash + ".json";
		Path target = root.resolve(relative);
		Files.createDirectories(target.getParent());
		Path temporary = Files.createTempFile(target.getParent(), "metadata-", ".tmp");
		try {
			Files.write(temporary, bytes);
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException ex) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
		return new Receipt(relative, hash);
	}

	static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	record Receipt(String ref, String sha256) { }
}
