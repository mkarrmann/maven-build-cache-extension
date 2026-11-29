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
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommandTemplateTest {

    @Test
    void valuesWithSpacesStayOneArgument() {
        Map<String, String> values = new HashMap<>();
        values.put("path", "v1/g/a/abc");
        values.put("target", "/tmp/my dir");

        assertEquals(
                Arrays.asList("fetch", "--from", "bucket/v1/g/a/abc", "/tmp/my dir"),
                new CommandTemplate("fetch  --from bucket/{path}\t{target}").render(values));
    }

    @Test
    void quotesGroupWords() {
        assertEquals(
                Arrays.asList("sh", "-c", "cp -R \"$0\" x", "a b", ""),
                new CommandTemplate("sh -c 'cp -R \"$0\" x' \"a b\" ''").render(Collections.emptyMap()));
    }

    @Test
    void rejectsEmptyOrUnbalancedCommands() {
        assertThrows(IllegalArgumentException.class, () -> new CommandTemplate("  "));
        assertThrows(IllegalArgumentException.class, () -> new CommandTemplate("sh -c 'exit 1"));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void reportsExitCodeAndOutput() throws IOException {
        CommandTemplate.Result result = new CommandTemplate("sh -c 'echo out; echo {word} >&2; exit 7'")
                .run(Collections.singletonMap("word", "err"), Duration.ofSeconds(30));

        assertEquals(7, result.getExitCode());
        assertEquals("out\nerr", result.getOutput());
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void killsACommandThatTakesTooLong() {
        assertThrows(
                IOException.class,
                () -> new CommandTemplate("sleep 60").run(Collections.emptyMap(), Duration.ofSeconds(1)));
    }
}
