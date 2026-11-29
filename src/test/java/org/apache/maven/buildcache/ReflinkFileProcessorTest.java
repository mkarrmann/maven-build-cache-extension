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

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledOnOs(OS.LINUX)
class ReflinkFileProcessorTest {

    private static final byte[] DATA = randomBytes(1 << 20);

    @Test
    void reflinkCopyCreatesParentsAndReplacesTarget(@TempDir Path dir) throws IOException {
        Path source = write(dir.resolve("source.zip"), DATA);
        Path target = dir.resolve("repo/a/b/target.zip");

        assertEquals(DATA.length, new ReflinkFileProcessor(0, "cp").copy(source.toFile(), target.toFile(), null));
        assertArrayEquals(DATA, Files.readAllBytes(target));

        byte[] replacement = randomBytes(1000);
        write(source, replacement);
        new ReflinkFileProcessor(0, "cp").copy(source.toFile(), target.toFile());
        assertArrayEquals(replacement, Files.readAllBytes(target));
        assertOnlyFiles(target.getParent(), "target.zip");
    }

    @Test
    void fallsBackToStreamCopyWhenCpFails(@TempDir Path dir) throws IOException {
        Path source = write(dir.resolve("source.zip"), DATA);
        Path target = dir.resolve("repo/a/target.zip");

        for (String cp : new String[] {"false", dir.resolve("no-such-cp").toString()}) {
            Files.deleteIfExists(target);
            assertEquals(DATA.length, new ReflinkFileProcessor(0, cp).copy(source.toFile(), target.toFile(), null));
            assertArrayEquals(DATA, Files.readAllBytes(target));
            assertOnlyFiles(target.getParent(), "target.zip");
        }
    }

    @Test
    void reportsProgressForListenedCopies(@TempDir Path dir) throws IOException {
        Path source = write(dir.resolve("source.zip"), DATA);
        File target = dir.resolve("target.zip").toFile();
        AtomicLong progressed = new AtomicLong();

        long copied = new ReflinkFileProcessor(0, "cp").copy(source.toFile(), target, new Listener(progressed));

        assertEquals(DATA.length, copied);
        assertEquals(DATA.length, progressed.get());
        assertArrayEquals(DATA, Files.readAllBytes(target.toPath()));
    }

    private static Path write(Path path, byte[] data) throws IOException {
        return Files.write(path, data);
    }

    private static void assertOnlyFiles(Path dir, String... names) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            assertArrayEquals(
                    names, files.map(p -> p.getFileName().toString()).sorted().toArray());
        }
    }

    private static byte[] randomBytes(int size) {
        byte[] bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        return bytes;
    }

    private static final class Listener implements ReflinkFileProcessor.ProgressListener {
        private final AtomicLong progressed;

        Listener(AtomicLong progressed) {
            this.progressed = progressed;
        }

        @Override
        public void progressed(ByteBuffer buffer) {
            progressed.addAndGet(buffer.remaining());
        }
    }
}
