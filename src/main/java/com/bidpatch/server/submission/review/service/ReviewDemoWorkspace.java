package com.bidpatch.server.submission.review.service;

import com.bidpatch.server.submission.review.service.ReviewDemoSeed.Fixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("review-demo")
public class ReviewDemoWorkspace implements ApplicationRunner {

	private final ReviewDemoSeed seed;
	private final JsonMapper json;
	private final Path root;
	private final Path example;
	private volatile Map<String, Long> reviewIds = Map.of();

	public ReviewDemoWorkspace(ReviewDemoSeed seed, JsonMapper json,
			@Value("${bidpatch.review-demo.root}") String root,
			@Value("${bidpatch.review-demo.example-document}") String example) {
		this.seed = seed;
		this.json = json;
		this.root = Path.of(root);
		this.example = Path.of(example);
	}

	@Override
	public void run(ApplicationArguments args) throws Exception {
		Files.createDirectories(root);
		byte[] normal = Files.readAllBytes(example);
		byte[] broken = "Fixture for an unreadable DOCX".getBytes(StandardCharsets.UTF_8);
		List<Fixture> fixtures = List.of(writeFixture("example", "example-proof.docx", normal),
				writeFixture("unreadable", "unreadable-proof.docx", broken));
		var prepared = seed.prepare(fixtures);
		Path staging = Files.createTempFile(root, ".review-manifest-", ".tmp");
		try {
			Files.write(staging, json.writeValueAsBytes(prepared.manifest()));
			Files.move(staging, root.resolve("review-manifest.json"), StandardCopyOption.ATOMIC_MOVE,
					StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(staging);
		}
		reviewIds = prepared.reviewIds();
	}

	public Long findReviewId(String scenario) {
		return reviewIds.get(scenario);
	}

	private Fixture writeFixture(String scenario, String name, byte[] content) throws Exception {
		Path file = root.resolve(name);
		if (Files.exists(file)) {
			if (!Arrays.equals(Files.readAllBytes(file), content)) {
				throw new IOException("다른 버전의 데모 서류가 있습니다. 별도 데모 폴더를 사용해 주세요.");
			}
		} else {
			Files.write(file, content, StandardOpenOption.CREATE_NEW);
		}
		String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
		return new Fixture(scenario, name, content.length, sha);
	}
}
