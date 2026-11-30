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
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ZahLargeFileTest {

    @TempDir
    Path dir;

    /**
     * A file over the chunk size is hashed through a mapping rather than read into one array; its hash must be the
     * hash of its bytes, so entries written before keep their keys.
     */
    @Test
    void aFileOverTheChunkSizeHashesLikeItsBytes() throws IOException {
        byte[] content = new byte[(int) Hash.CHUNK_BYTES + 12345];
        for (int i = 0; i < content.length; i++) {
            content[i] = (byte) (i * 31 + (i >>> 11));
        }
        Path file = Files.write(dir.resolve("big.bin"), content);
        HashAlgorithm xx = HashFactory.XX.createAlgorithm();

        assertEquals(xx.hash(content), xx.hash(file));
    }
}
