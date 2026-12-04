package org.soutalab.facet.forge.splash.cls;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import com.google.gson.JsonArray;

final class ClsAssets {
    private static final int MAX_TEXT_BYTES = 256 * 1024;
    private static final int MAX_IMAGE_BYTES = 16 * 1024 * 1024;
    private static final long MAX_PIXELS = 16L * 1024 * 1024;
    static final String NAMESPACE = "customloadingscreen";
    static final String DEFAULT_FONT = "minecraft:textures/font/ascii.png";

    interface Defaults {
        InputStream open(String namespace, String path) throws IOException;
    }

    private final Path game;
    private final Defaults defaults;
    private final List<Path> packs = new ArrayList<>();
    private final Map<String, BufferedImage> images = new HashMap<>();
    private long pixels;

    ClsAssets(Path game, Defaults defaults) throws IOException {
        this.game = game;
        this.defaults = defaults;
        byte[] options = read(game.resolve("options.txt"), MAX_TEXT_BYTES);
        if (options == null) return;
        for (String line : new String(options, StandardCharsets.UTF_8).split("\\R")) {
            if (!line.startsWith("resourcePacks:")) continue;
            try {
                JsonArray names = ClsScreen.readJson(line.substring("resourcePacks:".length())).getAsJsonArray();
                for (var name : names) {
                    String fileName = name.getAsString();
                    if (safe(fileName) && fileName.indexOf('/') < 0) packs.add(game.resolve("resourcepacks").resolve(fileName));
                    if (packs.size() == 128) break;
                }
                Collections.reverse(packs); // Minecraft lists enabled packs from lowest to highest priority.
            } catch (IOException | RuntimeException ignored) {
                packs.clear();
            }
            break;
        }
    }

    String config(String path) throws IOException {
        return text(read(game.resolve("config").resolve(path), MAX_TEXT_BYTES));
    }

    String text(String namespace, String path) throws IOException {
        return text(find(namespace, path, MAX_TEXT_BYTES));
    }

    private static String text(byte[] data) {
        return data == null ? null : new String(data, StandardCharsets.UTF_8);
    }

    BufferedImage image(String id) throws IOException {
        if (images.containsKey(id)) return images.get(id);
        String[] key = id.split(":", 2);
        String namespace = key.length == 2 ? key[0] : "minecraft";
        String path = key[key.length - 1];
        byte[] bytes = find(namespace, path, MAX_IMAGE_BYTES);
        BufferedImage image = null;
        if (bytes != null) {
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IOException("unknown image format");
                ImageReader reader = readers.next();
                try {
                    reader.setInput(input, true, true);
                    long area = (long) reader.getWidth(0) * reader.getHeight(0);
                    if (area <= 0 || area > MAX_PIXELS - pixels) throw new IOException("decoded image budget");
                    image = reader.read(0);
                    pixels += area;
                } finally {
                    reader.dispose();
                }
            }
        }
        images.put(id, image);
        return image;
    }

    private byte[] find(String namespace, String path, int limit) throws IOException {
        if (!namespace.matches("[a-z0-9_.-]+") || !safe(namespace) || !safe(path)) {
            throw new IOException("invalid resource path");
        }
        byte[] data = read(game.resolve("config").resolve(namespace).resolve(path), limit);
        if (data != null) return data;
        if (namespace.equals(NAMESPACE) && (path.startsWith("config/") || path.startsWith("image/"))) {
            data = read(game.resolve("config").resolve(namespace).resolve(path.substring(path.indexOf('/') + 1)), limit);
            if (data != null) return data;
        }
        data = read(game.resolve("resources").resolve(namespace).resolve(path), limit);
        if (data != null) return data;
        String entry = "assets/" + namespace + "/" + path;
        for (Path pack : packs) {
            if (Files.isDirectory(pack)) {
                data = read(pack.resolve(entry), limit);
            } else if (Files.isRegularFile(pack)) {
                try (ZipFile zip = new ZipFile(pack.toFile())) {
                    ZipEntry file = zip.getEntry(entry);
                    if (file != null) data = bytes(zip.getInputStream(file), limit);
                } catch (java.util.zip.ZipException ignored) {
                    continue;
                }
            }
            if (data != null) return data;
        }
        try (InputStream input = defaults.open(namespace, path)) {
            return input == null ? null : readBytes(input, limit);
        }
    }

    private static boolean safe(String path) {
        if (path.length() > 512 || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0) return false;
        for (String part : path.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..") || part.chars().anyMatch(Character::isISOControl)) {
                return false;
            }
        }
        return true;
    }

    private static byte[] read(Path file, int limit) throws IOException {
        return Files.isRegularFile(file) ? bytes(Files.newInputStream(file), limit) : null;
    }

    private static byte[] bytes(InputStream input, int limit) throws IOException {
        try (input) {
            return readBytes(input, limit);
        }
    }

    private static byte[] readBytes(InputStream input, int limit) throws IOException {
        byte[] data = input.readNBytes(limit + 1);
        if (data.length > limit) throw new IOException("resource byte budget");
        return data;
    }
}
