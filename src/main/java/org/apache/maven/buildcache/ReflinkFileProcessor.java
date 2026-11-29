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

import javax.annotation.Priority;
import javax.inject.Named;
import javax.inject.Singleton;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import org.eclipse.aether.internal.impl.DefaultFileProcessor;
import org.eclipse.aether.spi.io.FileProcessor;
import org.eclipse.aether.util.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolver {@link FileProcessor} that copies large files with {@code cp --reflink=auto}, so installing an artifact
 * into the local repository shares its blocks on copy-on-write filesystems instead of duplicating them. With
 * {@code maven.build.cache.restoreOnDiskArtifacts=false} a restored artifact is the cache entry itself, and
 * {@code install} would otherwise rewrite every multi-GB entry byte by byte. Copies that report progress, small
 * files, non-Linux systems and failed {@code cp} runs use {@link DefaultFileProcessor}. Like the default, the copy
 * goes to a temporary file next to the target, which is then atomically moved over it.
 */
@Singleton
@Named
@Priority(10)
public class ReflinkFileProcessor extends DefaultFileProcessor {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReflinkFileProcessor.class);

    private final long minBytes;

    private final String cp;

    public ReflinkFileProcessor() {
        this(CacheUtils.REFLINK_MIN_BYTES, "cp");
    }

    ReflinkFileProcessor(long minBytes, String cp) {
        this.minBytes = minBytes;
        this.cp = cp;
    }

    @Override
    public long copy(File source, File target, ProgressListener listener) throws IOException {
        if (listener == null && CacheUtils.IS_LINUX && source.isFile() && source.length() >= minBytes) {
            try (FileUtils.CollocatedTempFile temp = FileUtils.newTempFile(target.toPath())) {
                if (CacheUtils.reflink(cp, source.toPath(), temp.getPath())) {
                    long size = Files.size(temp.getPath());
                    temp.move();
                    LOGGER.debug("Reflinked {} to {}", source, target);
                    return size;
                }
            }
            LOGGER.debug("Reflink of {} to {} failed, copying instead", source, target);
        }
        return super.copy(source, target, listener);
    }
}
