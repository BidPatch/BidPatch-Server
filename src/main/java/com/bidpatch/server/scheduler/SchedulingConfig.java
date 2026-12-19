package com.bidpatch.server.scheduler;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on every periodic job in this package. {@code bidpatch.scheduling.enabled=false} stops all of them at
 * once, for example during a local check against real data. Each job keeps its own enable property as well.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "bidpatch.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfig {
}
