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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * A command line with {@code {name}} placeholders, run without a shell. The template is split into arguments on
 * whitespace before placeholders are replaced, so a value containing spaces stays one argument. Single or double
 * quotes group words into one argument.
 */
final class CommandTemplate {

    private static final int OUTPUT_TAIL_CHARS = 2000;

    private final String template;
    private final List<String> arguments;

    CommandTemplate(String template) {
        this.template = template;
        this.arguments = split(template);
        if (arguments.isEmpty()) {
            throw new IllegalArgumentException("Empty command");
        }
    }

    /**
     * The outcome of a command: its exit code and the end of what it printed.
     */
    static final class Result {
        private final int exitCode;
        private final String output;

        Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }

        int getExitCode() {
            return exitCode;
        }

        String getOutput() {
            return output;
        }
    }

    List<String> render(Map<String, String> values) {
        List<String> rendered = new ArrayList<>(arguments.size());
        for (String argument : arguments) {
            for (Map.Entry<String, String> value : values.entrySet()) {
                argument = argument.replace("{" + value.getKey() + "}", value.getValue());
            }
            rendered.add(argument);
        }
        return rendered;
    }

    /**
     * Runs the command and waits for it.
     *
     * @throws IOException if it cannot be started or does not finish within {@code timeout}; it is killed then
     */
    Result run(Map<String, String> values, Duration timeout) throws IOException {
        List<String> command = render(values);
        Path output = Files.createTempFile("maven-build-cache-command", ".log");
        try {
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(output.toFile())
                    .redirectInput(ProcessBuilder.Redirect.from(nullDevice()))
                    .start();
            boolean finished;
            try {
                finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while running " + command, e);
            }
            if (!finished) {
                process.destroyForcibly();
                throw new IOException("Timed out after " + timeout.getSeconds() + "s: " + command);
            }
            return new Result(process.exitValue(), tail(output));
        } finally {
            Files.deleteIfExists(output);
        }
    }

    @Override
    public String toString() {
        return template;
    }

    private static File nullDevice() {
        return new File(System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null");
    }

    private static String tail(Path output) throws IOException {
        String text = new String(Files.readAllBytes(output), StandardCharsets.UTF_8).trim();
        return text.length() <= OUTPUT_TAIL_CHARS ? text : "..." + text.substring(text.length() - OUTPUT_TAIL_CHARS);
    }

    static List<String> split(String command) {
        if (command == null) {
            return Collections.emptyList();
        }
        List<String> arguments = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inArgument = false;
        char quote = 0;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                inArgument = true;
            } else if (Character.isWhitespace(c)) {
                if (inArgument) {
                    arguments.add(current.toString());
                    current.setLength(0);
                    inArgument = false;
                }
            } else {
                current.append(c);
                inArgument = true;
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("Unbalanced quote in command: " + command);
        }
        if (inArgument) {
            arguments.add(current.toString());
        }
        return arguments;
    }
}
