package com.bidpatch.server.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bidpatch.server.notice.g2b.G2bLookupPolicy;
import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DemoProfileWiringTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(DemoReplayPolicy.class, G2bNoticeClient.class)
			.withPropertyValues("bidpatch.demo.revision-caps=R26BK01799561=000");

	@Test
	void demoProfileHandsTheReplayPolicyToTheG2bClient() {
		runner.withPropertyValues("spring.profiles.active=demo").run(context -> {
			assertEquals(1, context.getBeansOfType(G2bLookupPolicy.class).size());
			assertTrue(context.getBean(DemoReplayPolicy.class).revisionCaps().containsKey("R26BK01799561"));
		});
	}

	@Test
	void withoutTheDemoProfileThereIsNoReplayPolicy() {
		runner.run(context -> {
			assertTrue(context.getBeansOfType(G2bLookupPolicy.class).isEmpty());
			assertEquals(1, context.getBeansOfType(G2bNoticeClient.class).size());
		});
	}
}
