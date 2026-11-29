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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.io.FileUtils;
import org.apache.maven.buildcache.checksum.MavenProjectInput;
import org.apache.maven.buildcache.xml.Build;
import org.apache.maven.buildcache.xml.CacheConfig;
import org.apache.maven.buildcache.xml.CacheSource;
import org.apache.maven.buildcache.xml.XmlService;
import org.apache.maven.buildcache.xml.build.Artifact;
import org.apache.maven.buildcache.xml.build.ProjectsInputInfo;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Runs the transport against a directory standing in for the remote cache, with cp and sh as its commands.
 */
@EnabledOnOs({OS.LINUX, OS.MAC})
class CommandRemoteCacheRepositoryTest {

    private static final String GET = "sh -c 'echo get >> {url}/calls && cp -R {url}/{path}/. {target}'";
    private static final String EXISTS = "test -e {url}/{path}/buildinfo.xml";

    @TempDir
    Path remote;

    @TempDir
    Path cache;

    private final XmlService xmlService = new XmlService();
    private CacheConfig config;

    @BeforeEach
    void setUp() throws IOException {
        config = mock(CacheConfig.class);
        when(config.getUrl()).thenReturn(remote.toString());
        when(config.getId()).thenReturn("remote");
        when(config.isRemoteCacheEnabled()).thenReturn(true);
        when(config.getLocalRepositoryLocation()).thenReturn(cache.toString());
        when(config.getMaxLocalBuildsCached()).thenReturn(3);
        when(config.getRemoteGetCommand()).thenReturn(GET);
        when(config.getRemoteExistsCommand()).thenReturn(EXISTS);
        when(config.getRemoteCommandTimeoutSeconds()).thenReturn(30);

        Path build = remote.resolve(path("present"));
        Files.createDirectories(build.resolve("project-file"));
        Files.write(build.resolve("buildinfo.xml"), xmlService.toBytes(buildInfo()));
        Files.write(build.resolve("a.jar"), "jar".getBytes(StandardCharsets.UTF_8));
        Files.write(build.resolve("project-file/dependency-reduced-pom.xml"), "pom".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void restoresARemoteBuildWithItsFilesAndProjectFile() throws IOException {
        CommandRemoteCacheRepository repository = new CommandRemoteCacheRepository(xmlService, config);
        CacheContext context = context("present");

        Optional<Build> build = repository.findBuild(context);

        assertTrue(build.isPresent());
        assertEquals(CacheSource.REMOTE, build.get().getSource());
        assertEquals("a", build.get().getDto().getArtifact().getArtifactId());
        Path jar = cache.resolve("restored/a.jar");
        assertTrue(repository.getArtifactContent(context, artifact("a.jar"), jar));
        assertEquals("jar", read(jar));
        assertFalse(repository.getArtifactContent(context, artifact("missing.jar"), cache.resolve("missing.jar")));
        Path projectFiles = cache.resolve("restored/project-file");
        assertTrue(repository.getProjectFile(context, projectFiles));
        assertEquals("pom", read(projectFiles.resolve("dependency-reduced-pom.xml")));
    }

    @Test
    void handsOutOnlyFilesOfTheBuild() throws IOException {
        Files.write(remote.resolve("secret"), "secret".getBytes(StandardCharsets.UTF_8));
        CommandRemoteCacheRepository repository = new CommandRemoteCacheRepository(xmlService, config);
        CacheContext context = context("present");
        repository.findBuild(context);

        assertFalse(repository.getArtifactContent(context, artifact("../../../../../secret"), cache.resolve("x")));
        assertFalse(repository.getArtifactContent(
                context, artifact(remote.resolve("secret").toString()), cache.resolve("y")));
        assertTrue(Files.exists(remote.resolve("secret")));
    }

    @Test
    void fetchesEachBuildOnce() throws IOException {
        CommandRemoteCacheRepository repository = new CommandRemoteCacheRepository(xmlService, config);
        CacheContext context = context("present");

        repository.findBuild(context);
        repository.getArtifactContent(context, artifact("a.jar"), cache.resolve("a.jar"));
        repository.getProjectFile(context, cache.resolve("project-file"));

        assertEquals(1, getCalls());
    }

    @Test
    void missingBuildIsAMiss() throws IOException {
        when(config.isFailFast()).thenReturn(true);
        CommandRemoteCacheRepository repository = new CommandRemoteCacheRepository(xmlService, config);

        assertFalse(repository.findBuild(context("absent")).isPresent());
        assertFalse(repository.getArtifactContent(context("absent"), artifact("a.jar"), cache.resolve("a.jar")));
    }

    @Test
    void failingCommandIsAMissUnlessFailFast() throws IOException {
        when(config.getRemoteGetCommand()).thenReturn("sh -c 'exit 3'");

        assertFalse(new CommandRemoteCacheRepository(xmlService, config)
                .findBuild(context("present"))
                .isPresent());

        when(config.isFailFast()).thenReturn(true);
        CommandRemoteCacheRepository failFast = new CommandRemoteCacheRepository(xmlService, config);
        assertThrows(IllegalStateException.class, () -> failFast.findBuild(context("present")));
    }

    @Test
    void failingCommandIsAMissWhenExistsSaysSo() throws IOException {
        when(config.getRemoteGetCommand()).thenReturn("sh -c 'exit 3'");
        when(config.isFailFast()).thenReturn(true);

        assertFalse(new CommandRemoteCacheRepository(xmlService, config)
                .findBuild(context("absent"))
                .isPresent());
    }

    @Test
    void commandThatCannotStartIsAMiss() throws IOException {
        when(config.getRemoteGetCommand()).thenReturn("/nonexistent/fetch {path} {target}");
        when(config.getRemoteExistsCommand()).thenReturn(null);

        assertFalse(new CommandRemoteCacheRepository(xmlService, config)
                .findBuild(context("present"))
                .isPresent());
    }

    @Test
    void hungCommandTimesOutAsAMiss() throws IOException {
        when(config.getRemoteGetCommand()).thenReturn("sleep 60");
        when(config.getRemoteCommandTimeoutSeconds()).thenReturn(1);
        long start = System.nanoTime();

        assertFalse(new CommandRemoteCacheRepository(xmlService, config)
                .findBuild(context("present"))
                .isPresent());
        assertTrue(System.nanoTime() - start < 30_000_000_000L);
    }

    @Test
    void closeDeletesWhatWasFetchedButNotUsed() throws IOException {
        CommandRemoteCacheRepository repository = new CommandRemoteCacheRepository(xmlService, config);
        repository.findBuild(context("present"));
        assertEquals(1, stagingDirs());

        repository.close();

        assertEquals(0, stagingDirs());
    }

    @Test
    void localFirstReusesADownloadedBuildWithoutAskingTheRemote() throws IOException {
        Path jar = restoreThroughLocalCache();
        assertEquals("jar", read(jar));
        assertEquals(1, getCalls());

        when(config.isLocalFirst()).thenReturn(true);
        when(config.getRemoteGetCommand()).thenReturn("sh -c 'echo get >> {url}/calls; exit 3'");
        LocalCacheRepositoryImpl local =
                new LocalCacheRepositoryImpl(new CommandRemoteCacheRepository(xmlService, config), xmlService, config);
        CacheContext context = context("present");

        Optional<Build> build = local.findBuild(context);

        assertTrue(build.isPresent());
        assertEquals(jar, local.getArtifactFile(context, CacheSource.REMOTE, artifact("a.jar")));
        assertEquals(
                "pom",
                read(local.findProjectFile(context, CacheSource.REMOTE).get().getValue()));
        assertEquals(1, getCalls());
    }

    @Test
    void localFirstRestoresABuildWithoutProjectFileWithoutAskingTheRemote() throws IOException {
        FileUtils.deleteDirectory(
                remote.resolve(path("present")).resolve("project-file").toFile());
        restoreThroughLocalCache();

        when(config.isLocalFirst()).thenReturn(true);
        LocalCacheRepositoryImpl local =
                new LocalCacheRepositoryImpl(new CommandRemoteCacheRepository(xmlService, config), xmlService, config);
        CacheContext context = context("present");
        assertTrue(local.findBuild(context).isPresent());
        local.getArtifactFile(context, CacheSource.REMOTE, artifact("a.jar"));

        assertFalse(local.findProjectFile(context, CacheSource.REMOTE).isPresent());
        assertEquals(1, getCalls());
    }

    @Test
    void remoteFirstAsksTheRemoteAgain() throws IOException {
        restoreThroughLocalCache();

        new LocalCacheRepositoryImpl(new CommandRemoteCacheRepository(xmlService, config), xmlService, config)
                .findBuild(context("present"));

        assertEquals(2, getCalls());
    }

    /**
     * Restores the build through the local cache, as a session that finds it in the remote cache does.
     */
    private Path restoreThroughLocalCache() throws IOException {
        CommandRemoteCacheRepository remoteRepository = new CommandRemoteCacheRepository(xmlService, config);
        LocalCacheRepositoryImpl local = new LocalCacheRepositoryImpl(remoteRepository, xmlService, config);
        CacheContext context = context("present");
        assertTrue(local.findBuild(context).isPresent());
        Path jar = local.getArtifactFile(context, CacheSource.REMOTE, artifact("a.jar"));
        local.findProjectFile(context, CacheSource.REMOTE);
        remoteRepository.close();
        return jar;
    }

    private static String path(String checksum) {
        return MavenProjectInput.CACHE_IMPLEMENTATION_VERSION + "/g/a/" + checksum;
    }

    private static CacheContext context(String checksum) {
        MavenProject project = new MavenProject();
        project.setGroupId("g");
        project.setArtifactId("a");
        project.setVersion("1.0");
        ProjectsInputInfo inputInfo = new ProjectsInputInfo();
        inputInfo.setChecksum(checksum);
        return new CacheContext(project, inputInfo, mock(MavenSession.class));
    }

    private static Artifact artifact(String fileName) {
        Artifact artifact = new Artifact();
        artifact.setGroupId("g");
        artifact.setArtifactId("a");
        artifact.setFileName(fileName);
        return artifact;
    }

    private static org.apache.maven.buildcache.xml.build.Build buildInfo() {
        org.apache.maven.buildcache.xml.build.Build buildInfo = new org.apache.maven.buildcache.xml.build.Build();
        buildInfo.setCacheImplementationVersion(MavenProjectInput.CACHE_IMPLEMENTATION_VERSION);
        buildInfo.setArtifact(artifact("a.jar"));
        return buildInfo;
    }

    private int getCalls() throws IOException {
        Path calls = remote.resolve("calls");
        return Files.exists(calls) ? Files.readAllLines(calls).size() : 0;
    }

    private long stagingDirs() throws IOException {
        try (Stream<Path> files = Files.list(cache)) {
            Map<Boolean, Long> staging = files.collect(Collectors.partitioningBy(
                    p -> p.getFileName().toString().startsWith("remote-staging-"), Collectors.counting()));
            return staging.get(true);
        }
    }

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }
}
