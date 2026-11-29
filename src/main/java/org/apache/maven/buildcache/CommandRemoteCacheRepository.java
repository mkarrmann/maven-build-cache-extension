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

import javax.annotation.Nonnull;
import javax.inject.Inject;
import javax.inject.Named;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import org.apache.commons.io.FileUtils;
import org.apache.maven.SessionScoped;
import org.apache.maven.buildcache.checksum.MavenProjectInput;
import org.apache.maven.buildcache.xml.Build;
import org.apache.maven.buildcache.xml.CacheConfig;
import org.apache.maven.buildcache.xml.CacheSource;
import org.apache.maven.buildcache.xml.XmlService;
import org.apache.maven.buildcache.xml.build.Artifact;
import org.apache.maven.buildcache.xml.report.CacheReport;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A read-only remote cache that runs external commands (see the {@code command} element of {@code remote} in the
 * cache configuration), for stores Maven Resolver cannot reach, such as a blob store with its own client.
 * <p>
 * A build is fetched whole: {@code get} copies every file of the build into a staging directory, and the files are
 * then handed out from there. One command per build keeps the cost low when the client takes seconds to start.
 * Any failure, including a timeout, counts as a cache miss unless {@code maven.build.cache.failFast} is set, so the
 * project is built instead. Saving is never done here; populate the remote cache by other means.
 */
@SessionScoped
@Named("command")
public class CommandRemoteCacheRepository implements RemoteCacheRepository, Closeable {

    private static final Logger LOGGER = LoggerFactory.getLogger(CommandRemoteCacheRepository.class);

    private static final int EXIT_ABSENT = 1;
    private static final String PROJECT_FILE_DIR = "project-file";
    private static final String STAGING_PREFIX = "remote-staging-";
    private static final Duration ABANDONED_STAGING_AGE = Duration.ofDays(1);

    private final XmlService xmlService;
    private final CacheConfig cacheConfig;
    private final ConcurrentMap<String, FutureTask<Optional<Path>>> fetches = new ConcurrentHashMap<>();
    private Path stagingRoot;

    @Inject
    public CommandRemoteCacheRepository(XmlService xmlService, CacheConfig cacheConfig) {
        this.xmlService = xmlService;
        this.cacheConfig = cacheConfig;
        if (cacheConfig.isSaveToRemote()) {
            LOGGER.warn("The 'command' remote cache transport is read-only, builds will not be saved to {}", url());
        }
    }

    @Nonnull
    @Override
    public Optional<Build> findBuild(CacheContext context) throws IOException {
        Optional<Path> staged = fetch(context);
        if (!staged.isPresent()) {
            return Optional.empty();
        }
        Path buildInfo = staged.get().resolve(BUILDINFO_XML);
        return Optional.of(new Build(xmlService.loadBuild(buildInfo.toFile()), CacheSource.REMOTE));
    }

    @Override
    public boolean getArtifactContent(CacheContext context, Artifact artifact, Path target) throws IOException {
        Optional<Path> staged = fetch(context);
        if (!staged.isPresent()) {
            return false;
        }
        Path file = staged.get().resolve(artifact.getFileName()).normalize();
        if (!file.startsWith(staged.get()) || !Files.isRegularFile(file)) {
            LOGGER.info("Remote build {} has no file {}", getResourceUrl(context, ""), artifact.getFileName());
            return false;
        }
        Files.createDirectories(target.getParent());
        Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    @Override
    public boolean getProjectFile(CacheContext context, Path dir) throws IOException {
        Optional<Path> staged = fetch(context);
        if (!staged.isPresent() || !Files.isDirectory(staged.get().resolve(PROJECT_FILE_DIR))) {
            return false;
        }
        Files.createDirectories(dir.getParent());
        FileUtils.deleteDirectory(dir.toFile());
        Files.move(staged.get().resolve(PROJECT_FILE_DIR), dir);
        return true;
    }

    @Override
    public void saveBuildInfo(CacheResult cacheResult, Build build) {}

    @Override
    public void saveArtifactFile(CacheResult cacheResult, org.apache.maven.artifact.Artifact artifact) {}

    @Override
    public void saveCacheReport(String buildId, MavenSession session, CacheReport cacheReport) {}

    @Nonnull
    @Override
    public String getResourceUrl(CacheContext context, String filename) {
        return url() + "/" + buildPath(context) + "/" + filename;
    }

    @Nonnull
    @Override
    public Optional<Build> findBaselineBuild(MavenProject project) {
        return Optional.empty();
    }

    /**
     * Deletes whatever the session fetched but did not use.
     */
    @Override
    public void close() throws IOException {
        Path root;
        synchronized (this) {
            root = stagingRoot;
        }
        if (root != null) {
            FileUtils.deleteDirectory(root.toFile());
        }
    }

    /**
     * Fetches the build once per session; every caller asking for the same build waits for the same fetch.
     */
    private Optional<Path> fetch(CacheContext context) throws IOException {
        String path = buildPath(context);
        FutureTask<Optional<Path>> task = new FutureTask<>(() -> runGet(path));
        FutureTask<Optional<Path>> existing = fetches.putIfAbsent(path, task);
        if (existing != null) {
            task = existing;
        } else {
            task.run();
        }
        try {
            return task.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while fetching " + path, e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException) {
                throw (RuntimeException) e.getCause();
            }
            throw new IOException("Cannot fetch " + path, e.getCause());
        }
    }

    private Optional<Path> runGet(String path) throws IOException {
        String getCommand = cacheConfig.getRemoteGetCommand();
        if (getCommand == null || getCommand.trim().isEmpty()) {
            return failure(path, "no get command is configured", null);
        }
        Path target = Files.createTempDirectory(stagingRoot(), "build-");
        long start = System.nanoTime();
        try {
            CommandTemplate.Result result = new CommandTemplate(getCommand).run(values(path, target), timeout());
            if (result.getExitCode() == 0 && Files.isRegularFile(target.resolve(BUILDINFO_XML))) {
                LOGGER.info(
                        "Fetched {}/{} from remote cache in {} ms",
                        url(),
                        path,
                        Duration.ofNanos(System.nanoTime() - start).toMillis());
                return Optional.of(target);
            }
            FileUtils.deleteDirectory(target.toFile());
            if (result.getExitCode() == 0 || isAbsent(path)) {
                LOGGER.info("Cache item not found: {}/{}", url(), path);
                return Optional.empty();
            }
            return failure(path, "get exited with " + result.getExitCode() + ": " + result.getOutput(), null);
        } catch (IOException | RuntimeException e) {
            FileUtils.deleteDirectory(target.toFile());
            return failure(path, e.toString(), e);
        }
    }

    /**
     * Asks the optional exists command whether the build is missing. Without one, any failed get counts as missing.
     */
    private boolean isAbsent(String path) {
        String existsCommand = cacheConfig.getRemoteExistsCommand();
        if (existsCommand == null || existsCommand.trim().isEmpty()) {
            return true;
        }
        try {
            CommandTemplate.Result result =
                    new CommandTemplate(existsCommand).run(values(path, stagingRoot()), timeout());
            return result.getExitCode() == EXIT_ABSENT;
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("exists failed for {}", path, e);
            return false;
        }
    }

    private Optional<Path> failure(String path, String reason, Exception cause) {
        String message = "Cannot fetch " + url() + "/" + path + " from remote cache: " + reason;
        if (cacheConfig.isFailFast()) {
            throw new IllegalStateException(message, cause);
        }
        LOGGER.warn(message);
        return Optional.empty();
    }

    private Map<String, String> values(String path, Path target) {
        Map<String, String> values = new HashMap<>();
        values.put("url", url());
        values.put("path", path);
        values.put("target", target.toString());
        return values;
    }

    private Duration timeout() {
        return Duration.ofSeconds(cacheConfig.getRemoteCommandTimeoutSeconds());
    }

    private String url() {
        return cacheConfig.getUrl();
    }

    /**
     * Staging lives next to the local cache so that files move into it without a copy.
     */
    private synchronized Path stagingRoot() throws IOException {
        if (stagingRoot == null) {
            String location = cacheConfig.getLocalRepositoryLocation();
            Path parent = location != null ? Paths.get(location) : Paths.get(System.getProperty("java.io.tmpdir"));
            Files.createDirectories(parent);
            deleteAbandonedStaging(parent);
            stagingRoot = Files.createTempDirectory(parent, STAGING_PREFIX);
        }
        return stagingRoot;
    }

    /**
     * A build that was killed leaves its staging behind. Another build may be using the same parent, so only old
     * directories are removed.
     */
    private static void deleteAbandonedStaging(Path parent) {
        long cutoff = System.currentTimeMillis() - ABANDONED_STAGING_AGE.toMillis();
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(parent, STAGING_PREFIX + "*")) {
            for (Path dir : dirs) {
                if (Files.getLastModifiedTime(dir).toMillis() < cutoff) {
                    FileUtils.deleteDirectory(dir.toFile());
                }
            }
        } catch (IOException e) {
            LOGGER.debug("Cannot delete abandoned staging in {}", parent, e);
        }
    }

    private static String buildPath(CacheContext context) {
        MavenProject project = context.getProject();
        return MavenProjectInput.CACHE_IMPLEMENTATION_VERSION + "/" + project.getGroupId() + "/"
                + project.getArtifactId() + "/" + context.getInputInfo().getChecksum();
    }
}
