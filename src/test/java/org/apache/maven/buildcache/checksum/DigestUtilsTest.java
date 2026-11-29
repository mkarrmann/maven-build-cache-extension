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
package org.apache.maven.buildcache.checksum;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.apache.maven.buildcache.hash.HashFactory;
import org.apache.maven.buildcache.xml.build.DigestItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledOnOs({OS.LINUX, OS.MAC})
class DigestUtilsTest {

    @TempDir
    Path dir;

    /**
     * The same checkout at two depths, e.g. /home/me/wt/x and /data/repos/x, reading the JDK that runs the test.
     */
    @Test
    void fileOutsideTheCheckoutHashesTheSameWhereverTheCheckoutIs() throws IOException {
        Path java = Paths.get(System.getProperty("java.home"), "bin", "java").toAbsolutePath();
        Path base = dir.toAbsolutePath();
        assumeTrue(Files.isRegularFile(java) && !java.getName(0).equals(base.getName(0)));
        Path shallow = Files.createDirectories(base.resolve("repo/module"));
        Path deep = Files.createDirectories(base.resolve("home/me/wt/repo/module"));

        DigestItem fromShallow = DigestUtils.file(HashFactory.XX.createChecksum(16), shallow, java);
        DigestItem fromDeep = DigestUtils.file(HashFactory.XX.createChecksum(16), deep, java);

        assertEquals(java.toString(), fromShallow.getValue());
        assertEquals(fromShallow.getHash(), fromDeep.getHash());
    }

    @Test
    void fileInsideTheCheckoutKeepsItsRelativePath() throws IOException {
        Path module = Files.createDirectories(dir.resolve("repo/module"));
        Path config = Files.createDirectories(dir.resolve("repo/config")).resolve("checks.xml");
        Files.write(config, "<checks/>".getBytes(StandardCharsets.UTF_8));

        assertEquals(
                "../config/checks.xml",
                DigestUtils.file(HashFactory.XX.createChecksum(16), module, config)
                        .getValue());
    }
}
