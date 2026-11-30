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
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

import net.openhft.hashing.LongHashFunction;

import static java.nio.channels.FileChannel.MapMode.READ_ONLY;
import static java.nio.file.StandardOpenOption.READ;

/**
 * Zero-Allocation-Hash based factory
 */
public class Zah implements Hash.Factory {

    private final String name;
    private final LongHashFunction hash;
    private final Hash.MemoryPolicy memoryPolicy;

    public Zah(String name, LongHashFunction hash, Hash.MemoryPolicy memoryPolicy) {
        this.name = name;
        this.hash = hash;
        this.memoryPolicy = memoryPolicy != null ? memoryPolicy : Hash.MemoryPolicy.Standard;
    }

    @Override
    public String getAlgorithm() {
        return name;
    }

    @Override
    public Hash.Algorithm algorithm() {
        switch (memoryPolicy) {
            case MemoryMappedBuffers:
                return new AlgorithmWithMM();
            default:
                return new Algorithm();
        }
    }

    @Override
    public Hash.Checksum checksum(int count) {
        return new Zah.Checksum(ByteBuffer.allocate(capacity(count)));
    }

    static int capacity(int count) {
        // Java 8: Long.BYTES
        return count * Long.SIZE / Byte.SIZE;
    }

    class Algorithm implements Hash.Algorithm {

        @Override
        public byte[] hash(byte[] array) {
            return HexUtils.toByteArray(hash.hashBytes(array));
        }

        @Override
        public byte[] hash(Path path) throws IOException {
            long size = Files.size(path);
            if (size > Hash.MAX_WHOLE_FILE_BYTES) {
                return hashLarge(path);
            }
            return hash(readFully(path, size));
        }
    }

    /**
     * Reads a file into one array, as Files.readAllBytes does, but in bounded reads: reading into a heap array goes
     * through a temporary direct buffer as large as each read, so one read of a multi-GB artifact reserves that much
     * direct memory, and a parallel build hashing several at once runs out of it.
     */
    static byte[] readFully(Path path, long size) throws IOException {
        byte[] content = new byte[(int) size];
        ByteBuffer buffer = ByteBuffer.wrap(content);
        try (FileChannel channel = FileChannel.open(path, READ)) {
            while (buffer.position() < buffer.capacity()) {
                buffer.limit((int) Math.min(buffer.capacity(), (long) buffer.position() + Hash.READ_BYTES));
                if (channel.read(buffer) < 0) {
                    throw new java.io.EOFException("File shrank while reading: " + path);
                }
            }
        }
        return content;
    }

    /**
     * Hash of a file too large for one byte array or one mapping (over 2 GiB): the hash of its
     * consecutive 64 MiB chunk hashes. Files that fit are hashed whole, unchanged, so their
     * checksums match an unpatched extension's.
     */
    private byte[] hashLarge(Path path) throws IOException {
        long size = Files.size(path);
        ByteBuffer chunkHashes =
                ByteBuffer.allocate((int) ((size + Hash.CHUNK_BYTES - 1) / Hash.CHUNK_BYTES) * Long.BYTES);
        byte[] chunk = new byte[(int) Hash.CHUNK_BYTES];
        try (java.io.InputStream in = Files.newInputStream(path)) {
            while (true) {
                int filled = 0;
                for (int n;
                        filled < chunk.length
                                && (n = in.read(chunk, filled, Math.min(chunk.length - filled, (int) Hash.READ_BYTES)))
                                        > 0; ) {
                    filled += n;
                }
                if (filled == 0) {
                    break;
                }
                chunkHashes.putLong(hash.hashBytes(chunk, 0, filled));
            }
        }
        return HexUtils.toByteArray(hash.hashBytes(chunkHashes.array(), 0, chunkHashes.position()));
    }

    class AlgorithmWithMM implements Hash.Algorithm {

        @Override
        public byte[] hash(byte[] array) {
            return HexUtils.toByteArray(hash.hashBytes(array));
        }

        @Override
        public byte[] hash(Path path) throws IOException {
            if (Files.size(path) > Hash.MAX_WHOLE_FILE_BYTES) {
                return hashLarge(path);
            }
            try (FileChannel channel = FileChannel.open(path, READ);
                    CloseableBuffer buffer = CloseableBuffer.mappedBuffer(channel, READ_ONLY)) {
                return HexUtils.toByteArray(hash.hashBytes(buffer.getBuffer()));
            }
        }
    }

    class Checksum implements Hash.Checksum {

        private final ByteBuffer buffer;

        Checksum(ByteBuffer buffer) {
            this.buffer = buffer;
        }

        @Override
        public void update(byte[] hash) {
            buffer.put(hash);
        }

        @Override
        public byte[] digest() {
            return HexUtils.toByteArray(hash.hashBytes(buffer, 0, buffer.position()));
        }
    }
}
