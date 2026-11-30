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
package org.apache.maven.buildcache.hash;

import java.io.IOException;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZahLargeFileTest {

    @TempDir
    Path dir;

    private Path bigFile(byte[] content) throws IOException {
        for (int i = 0; i < content.length; i++) {
            content[i] = (byte) (i * 31 + (i >>> 11));
        }
        return Files.write(dir.resolve("big.bin"), content);
    }

    /** A large file is read in bounded pieces; its hash must stay the hash of its bytes, so entries keep their keys. */
    @Test
    void aLargeFileHashesLikeItsBytes() throws IOException {
        byte[] content = new byte[(int) Hash.CHUNK_BYTES + 12345];
        Path file = bigFile(content);
        HashAlgorithm xx = HashFactory.XX.createAlgorithm();

        assertEquals(xx.hash(content), xx.hash(file));
    }

    /**
     * Reading a file into a heap array goes through a temporary direct buffer as large as each read. Hashing a large
     * file must hold no more direct memory than a bounded read, or a parallel build hashing several multi-GB artifacts
     * runs out of it.
     */
    @Test
    void hashingALargeFileHoldsLittleDirectMemory() throws Exception {
        Path file = bigFile(new byte[(int) Hash.CHUNK_BYTES + 12345]);
        BufferPoolMXBean direct = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
                .filter(pool -> pool.getName().equals("direct"))
                .findFirst()
                .orElseThrow(IllegalStateException::new);
        AtomicLong growth = new AtomicLong();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        // A fresh thread: the JDK caches temporary direct buffers per thread, and keeps them while it lives.
        Thread hashing = new Thread(() -> {
            try {
                long before = direct.getTotalCapacity();
                HashFactory.XX.createAlgorithm().hash(file);
                growth.set(direct.getTotalCapacity() - before);
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        hashing.start();
        hashing.join();

        assertNull(failure.get());
        assertTrue(growth.get() <= 16L << 20, "direct memory grew by " + growth.get() + " bytes");
    }
}
