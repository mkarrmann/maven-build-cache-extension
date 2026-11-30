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

import org.apache.maven.artifact.Artifact;
import org.apache.maven.buildcache.xml.CacheConfig;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Build;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StagePreExistingArtifactsTest {

    @TempDir
    Path root;

    private final CacheConfig cacheConfig = mock(CacheConfig.class);

    private final CacheControllerImpl controller =
            new CacheControllerImpl(null, null, null, null, null, null, cacheConfig, null, null, null);

    private MavenSession session() {
        MavenExecutionRequest request = mock(MavenExecutionRequest.class);
        when(request.getMultiModuleProjectDirectory()).thenReturn(root.toFile());
        MavenSession session = mock(MavenSession.class);
        when(session.getRequest()).thenReturn(request);
        return session;
    }

    private MavenProject project(Path artifactFile) {
        MavenProject project = new MavenProject();
        project.setGroupId("g");
        project.setArtifactId("a");
        project.setVersion("1");
        Build build = new Build();
        build.setDirectory(root.resolve("target").toString());
        project.setBuild(build);
        Artifact artifact = mock(Artifact.class);
        when(artifact.getFile()).thenReturn(artifactFile == null ? null : artifactFile.toFile());
        project.setArtifact(artifact);
        return project;
    }

    /**
     * After a clean there is nothing to stage, and the root's build directory must not appear: a build that links
     * it elsewhere, such as an out-of-tree build, creates it later and fails if a directory is already there.
     */
    @Test
    void nothingToStageLeavesTheRootBuildDirectoryAlone() throws IOException {
        controller.stagePreExistingArtifacts(session(), project(null));

        assertFalse(Files.exists(root.resolve("target")));
    }

    @Test
    void anExistingArtifactIsMovedToStaging() throws IOException {
        Path jar = Files.createDirectories(root.resolve("target")).resolve("a-1.jar");
        Files.write(jar, new byte[] {1});

        controller.stagePreExistingArtifacts(session(), project(jar));

        assertFalse(Files.exists(jar));
        assertTrue(Files.isRegularFile(root.resolve("target/maven-build-cache-extension/target/a-1.jar")));
    }
}
