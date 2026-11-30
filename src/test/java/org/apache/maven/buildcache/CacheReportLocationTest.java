/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.buildcache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;

import org.apache.maven.buildcache.xml.CacheConfig;
import org.apache.maven.buildcache.xml.XmlService;
import org.apache.maven.buildcache.xml.report.CacheReport;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CacheReportLocationTest {

    @TempDir
    Path tmp;

    private LocalCacheRepositoryImpl repository(Path cache) {
        CacheConfig config = mock(CacheConfig.class);
        when(config.getLocalRepositoryLocation()).thenReturn(cache.toString());
        return new LocalCacheRepositoryImpl(new RemoteCacheRepositoryNoOp(), new XmlService(), config);
    }

    private MavenSession session(Path root) {
        MavenExecutionRequest request = mock(MavenExecutionRequest.class);
        when(request.getMultiModuleProjectDirectory()).thenReturn(root.toFile());
        MavenSession session = mock(MavenSession.class);
        when(session.getRequest()).thenReturn(request);
        return session;
    }

    /**
     * A build whose root project was restored never ran the steps that create the root's build directory; the report
     * must not create it either, since a build that links that directory elsewhere fails on a real directory.
     */
    @Test
    void theReportGoesToTheLocalCacheNotTheCheckout() throws IOException {
        Path root = Files.createDirectories(tmp.resolve("checkout"));
        Path cache = tmp.resolve("cache");

        repository(cache).saveCacheReport("b1", session(root), new CacheReport());

        assertFalse(Files.exists(root.resolve("target")));
        assertTrue(Files.isRegularFile(cache.resolve("reports/cache-report.b1.xml")));
    }

    @Test
    void reportsOlderThanAWeekAreRemoved() throws IOException {
        Path cache = tmp.resolve("cache");
        Path old = Files.createDirectories(cache.resolve("reports")).resolve("cache-report.b0.xml");
        Files.write(old, new byte[0]);
        Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofDays(8))));

        repository(cache).saveCacheReport("b1", session(tmp), new CacheReport());

        assertFalse(Files.exists(old));
        assertTrue(Files.isRegularFile(cache.resolve("reports/cache-report.b1.xml")));
    }
}
