package org.modfs.xposedmenu;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public final class RootShell {

    private RootShell() {}

    public static class Result {
        public final int exitCode;
        public final String output;

        Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }

        public boolean isSuccess() {
            return exitCode == 0;
        }
    }

    public static Result exec(String command, long timeoutMs)
            throws Exception {

        Process process = new ProcessBuilder(
                "su", "-c", command
        ).redirectErrorStream(true).start();

        ByteArrayOutputStream output = new ByteArrayOutputStream();

        Thread reader = new Thread(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] buffer = new byte[4096];
                int len;

                while ((len = in.read(buffer)) != -1) {
                    output.write(buffer, 0, len);
                }
            } catch (Exception ignored) {
            }
        });

        reader.start();

        boolean finished = process.waitFor(
                timeoutMs, TimeUnit.MILLISECONDS
        );

        if (!finished) {
            process.destroyForcibly();
            reader.join(1000);
            throw new RuntimeException("Root command timeout: " + command);
        }

        reader.join(1000);

        return new Result(
                process.exitValue(),
                new String(output.toByteArray(), StandardCharsets.UTF_8)
        );
    }
}