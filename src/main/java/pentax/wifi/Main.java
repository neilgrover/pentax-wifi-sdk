package pentax.wifi;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class Main {
    private static final String USAGE =
            """
            pentax-wifi [--url http://192.168.0.1] <command>
              info
              setting <key>
              set <key> <camera-value>
              focus-at <x-percent> <y-percent>
              green
              preview <destination.jpg>
              list <sd1|sd2>
              shoot [--af]
              download <sd1|sd2|auto> <folder> <file> [destination]
            """;

    public static void main(String[] args) {
        try {
            run(args);
        } catch (PentaxCamera.CaptureRejected e) {
            System.err.println(e.getMessage());
            System.exit(3);
        } catch (PentaxCamera.CaptureUnknown e) {
            System.err.println(e.getMessage());
            System.exit(4);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.print(USAGE);
            System.exit(2);
        } catch (IOException | InterruptedException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException, InterruptedException {
        String base = PentaxCamera.DEFAULT_URL;
        if (args.length >= 2 && args[0].equals("--url")) {
            base = args[1];
            args = Arrays.copyOfRange(args, 2, args.length);
        }
        if (args.length == 0 || args[0].equals("--help")) {
            System.out.print(USAGE);
            return;
        }
        String bind = System.getenv("PENTAX_LOCAL_ADDRESS");
        PentaxCamera camera =
                new PentaxCamera(
                        base,
                        bind == null || bind.isBlank()
                                ? null
                                : java.net.InetAddress.getByName(bind));
        switch (args[0]) {
            case "info" -> {
                require(args.length == 1);
                System.out.println(camera.info().toPrettyString());
            }
            case "setting" -> {
                require(args.length == 2);
                var setting = camera.readSetting(setting(args[1]));
                System.out.println("Current: " + setting.current());
                System.out.println("Choices: " + String.join(", ", setting.choices()));
            }
            case "set" -> {
                require(args.length == 3);
                var key = setting(args[1]);
                var current = camera.readSetting(key);
                require(current.choices().contains(args[2]));
                camera.set(key, args[2]);
                String applied = camera.readSetting(key).current();
                if (!args[2].equals(applied)) {
                    throw new IOException(
                            "Camera reports " + applied + " after requesting " + args[2]);
                }
                System.out.println(applied);
            }
            case "focus-at" -> {
                require(args.length == 3);
                camera.focusAt(Integer.parseInt(args[1]), Integer.parseInt(args[2]));
                System.out.println("Focus achieved");
            }
            case "green" -> {
                require(args.length == 1);
                camera.resetExposure();
                System.out.println("Exposure reset requested");
            }
            case "preview" -> {
                require(args.length == 2);
                save(
                        Path.of(args[1]),
                        out -> {
                            try (var live = camera.liveView()) {
                                byte[] jpeg = live.nextFrame();
                                if (jpeg == null)
                                    throw new IOException("Camera returned no live view frame");
                                out.write(jpeg);
                            }
                        });
            }
            case "list" -> {
                require(args.length == 2);
                for (PentaxCamera.Photo photo : camera.list(args[1])) print(photo);
            }
            case "shoot" -> {
                require(args.length == 1 || args.length == 2 && args[1].equals("--af"));
                print(camera.capture(args.length == 2));
            }
            case "download" -> {
                require(args.length == 4 || args.length == 5);
                String storage = args[1].equals("auto") ? null : args[1];
                var photo = new PentaxCamera.Photo(storage, args[2], args[3]);
                save(
                        Path.of(args.length == 5 ? args[4] : args[3]),
                        out -> camera.download(photo, out));
            }
            default -> throw new IllegalArgumentException("Unknown command " + args[0]);
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid command arguments");
    }

    private static void print(PentaxCamera.Photo photo) {
        System.out.printf(
                "%s\t%s\t%s%n",
                photo.storage() == null ? "auto" : photo.storage(),
                photo.folder(),
                photo.filename());
    }

    private static PentaxCamera.Setting setting(String key) {
        return PentaxCamera.Setting.valueOf(
                key.toUpperCase(java.util.Locale.ROOT).replace('-', '_'));
    }

    private interface Write {
        void to(OutputStream out) throws IOException;
    }

    private static void save(Path requested, Write write) throws IOException {
        Path destination = requested.toAbsolutePath().normalize();
        if (Files.exists(destination))
            throw new IOException("Destination already exists: " + destination);
        Path partial = Files.createTempFile(destination.getParent(), ".pentax-", ".part");
        try {
            try (OutputStream out = Files.newOutputStream(partial)) {
                write.to(out);
            }
            Files.move(partial, destination);
            System.out.println(destination);
        } finally {
            Files.deleteIfExists(partial);
        }
    }
}
