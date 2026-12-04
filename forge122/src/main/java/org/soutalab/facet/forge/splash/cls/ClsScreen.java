package org.soutalab.facet.forge.splash.cls;

import static org.soutalab.facet.forge.splash.cls.ClsExpression.invalid;
import static org.soutalab.facet.forge.splash.cls.ClsExpression.number;
import static org.soutalab.facet.forge.splash.cls.ClsExpression.truth;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.RescaleOp;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

final class ClsScreen {
    private static final int MAX_ELEMENTS = 64;
    private static final int MAX_HISTORY = 64;
    private static final Pattern SIGNATURE = Pattern.compile("([a-zA-Z_]\\w*)\\(([^()]*)\\)");
    private static final ClsExpression ALWAYS = ClsExpression.literal(true);
    private static final ClsExpression ZERO = ClsExpression.literal(0L);
    private static final ClsExpression ONE = ClsExpression.literal(1L);
    private static final ClsExpression WHITE = ClsExpression.literal(0xffffffffL);

    private enum Anchor {
        TOP_LEFT(0, 0), TOP_CENTER(.5, 0), TOP_RIGHT(1, 0),
        CENTER_LEFT(0, .5), CENTER(.5, .5), CENTER_RIGHT(1, .5),
        BOTTOM_LEFT(0, 1), BOTTOM_CENTER(.5, 1), BOTTOM_RIGHT(1, 1);

        final double x;
        final double y;

        Anchor(double x, double y) {
            this.x = x;
            this.y = y;
        }
    }

    private record Rect(ClsExpression x, ClsExpression y, ClsExpression width, ClsExpression height) {
        static Rect parse(JsonObject object, ClsExpression width, ClsExpression height) {
            return new Rect(expression(object, "x", ZERO), expression(object, "y", ZERO),
                    expression(object, "width", width), expression(object, "height", height));
        }
    }

    private record History(Factory owner, Map<String, Object> saved, long index) {}

    private static final class Factory {
        final ClsExpression change;
        final Map<String, ClsExpression> locals;
        final Map<String, ClsExpression> kept;
        final Element element;
        final ArrayDeque<History> entries = new ArrayDeque<>();
        Object previous;
        long count;

        Factory(ClsExpression change, Map<String, ClsExpression> locals, Map<String, ClsExpression> kept,
                Element element) {
            this.change = change;
            this.locals = locals;
            this.kept = kept;
            this.element = element;
        }
    }

    private static final class Element {
        final Anchor positionAnchor;
        final Anchor offsetAnchor;
        final Rect position;
        final Rect uv;
        final ClsExpression condition;
        final ClsExpression wrapperCondition;
        final ClsExpression colour;
        final boolean explicitAlpha;
        final ClsExpression text;
        final ClsExpression shadow;
        final BufferedImage image;
        final ClsFont font;

        Element(JsonObject data, ClsExpression wrapperCondition, ClsAssets assets,
                Map<String, ClsFont> fonts) throws IOException {
            boolean isText = switch (property(data, "parent", "")) {
                case "builtin/text" -> true;
                case "builtin/image" -> false;
                default -> throw invalid("unsupported render parent");
            };
            positionAnchor = Anchor.valueOf(property(data, "position_type", "TOP_LEFT"));
            offsetAnchor = Anchor.valueOf(property(data, "offset_pos", positionAnchor.name()));
            this.wrapperCondition = wrapperCondition;
            condition = expression(data, "should_render", ALWAYS);
            colour = expression(data, "colour", WHITE);
            explicitAlpha = property(data, "colour", "").strip().replace("_", "")
                    .matches("0[xX][0-9a-fA-F]{8}");
            text = isText ? expression(data, "text", ClsExpression.literal("")) : null;
            shadow = expression(data, "shadow", ALWAYS);
            String id = property(data, "image", isText ? ClsAssets.DEFAULT_FONT : "");
            image = isText ? null : assets.image(id);
            if (!isText && image == null) throw new IOException("missing image " + id);
            if (isText && !fonts.containsKey(id)) {
                if (fonts.size() >= 8) throw invalid("font sheet limit");
                BufferedImage sheet = assets.image(id);
                fonts.put(id, new ClsFont(sheet));
            }
            font = isText ? fonts.get(id) : null;
            position = Rect.parse(object(data, "position"), isText ? ZERO : ClsExpression.literal((long) image.getWidth()),
                    isText ? ZERO : ClsExpression.literal((long) image.getHeight()));
            uv = Rect.parse(object(data, "texture"), ONE, ONE);
        }

    }

    private BufferedImage tinted;
    private BufferedImage tintSource;
    private int tint;

    private BufferedImage tintedImage(BufferedImage image, int color) {
        if (color == 0xffffffff) return image;
        if (image != tintSource || tint != color) {
            int w = image.getWidth();
            int h = image.getHeight();
            if (tinted == null || tinted.getWidth() < w || tinted.getHeight() < h) {
                tinted = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            }
            // Draw through an ARGB raster to handle indexed and grayscale PNGs.
            BufferedImage region = tinted.getSubimage(0, 0, w, h);
            Graphics2D g = region.createGraphics();
            try {
                g.setComposite(java.awt.AlphaComposite.Src);
                g.drawImage(image, 0, 0, null);
            } finally {
                g.dispose();
            }
            float[] scales = { (color >>> 16 & 255) / 255f, (color >>> 8 & 255) / 255f,
                    (color & 255) / 255f, (color >>> 24) / 255f };
            new RescaleOp(scales, new float[4], null).filter(region.getRaster(), region.getRaster());
            tintSource = image;
            tint = color;
        }
        return tinted.getSubimage(0, 0, image.getWidth(), image.getHeight());
    }

    private final ClsAssets assets;
    private final List<Element> elements = new ArrayList<>();
    private final List<Factory> factories = new ArrayList<>();
    private final ArrayDeque<History> history = new ArrayDeque<>();
    private final Map<String, ClsExpression> variables;
    private final Map<String, ClsExpression.Function> functions = new HashMap<>();
    private final Map<String, ClsFont> fonts = new HashMap<>();
    private final List<String> tips;
    private final Map<String, String> translations = new HashMap<>();
    private final ClsExpression.Builtins builtins = this::builtin;
    private final long seed = ThreadLocalRandom.current().nextLong();
    private final Color background;
    private final List<BufferedImage> slides = new ArrayList<>();
    private int warnings;

    static ClsScreen load(ClsAssets assets, ClsSettings settings, String language) throws IOException {
        String root = settings.root();
        if (root.equals("builtin/random")) {
            if (settings.random().isEmpty()) root = "sample/default";
            else root = settings.random().get(ThreadLocalRandom.current().nextInt(settings.random().size()));
        }
        JsonObject data;
        if (List.of("sample/default", "sample/white", "sample/scrolling", "sample/slideshow").contains(root)) {
            data = readJson(PRESET).getAsJsonObject();
            if (root.equals("sample/scrolling")) {
                data.add("factories", readJson(SCROLLING));
            }
        } else {
            String definition;
            if (root.startsWith("config/")) {
                definition = assets.text(ClsAssets.NAMESPACE, "config/" + root.substring(7) + ".json");
            } else {
                definition = reference(assets, "config", root);
            }
            if (definition == null) throw new IOException("missing screen " + root);
            data = readJson(definition).getAsJsonObject();
        }
        return new ClsScreen(assets, data, root, language);
    }

    private ClsScreen(ClsAssets assets, JsonObject data, String root, String language) throws IOException {
        this.assets = assets;
        boolean white = root.equals("sample/white");
        this.background = white ? Color.WHITE : Color.BLACK;
        if (white) {
            data.getAsJsonArray("renders").get(0).getAsJsonObject().addProperty("colour", "0xff222222");
        }
        this.variables = expressions(data.get("variables"));
        readFunctions(data.get("functions"));
        String tipFile = assets.config("customloadingscreen_tips.txt");
        this.tips = tipFile == null ? List.of() : tipFile.lines().map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#")).limit(2048).toList();
        readLanguage("en_us");
        if (language != null && !language.equals("en_us") && language.matches("[a-zA-Z0-9_]+")) readLanguage(language);

        readElements(data.get("renders"), elements);
        JsonElement factoriesJson = data.get("factories");
        if (factoriesJson != null && factoriesJson.isJsonArray()) {
            int factoryCount = 0;
            for (JsonElement item : factoriesJson.getAsJsonArray()) {
                if (++factoryCount > MAX_ELEMENTS) break;
                try {
                    JsonObject factory = item.getAsJsonObject();
                    if (!property(factory, "parent", "").equals("builtin/change")) continue;
                    factories.add(new Factory(expression(factory, "change", ALWAYS), expressions(factory.get("variables")),
                            expressions(factory.get("kept_variables")), element(factory.get("to_create"))));
                } catch (IOException | IllegalArgumentException | IllegalStateException error) {
                    warn(error);
                }
            }
        }
        if (root.equals("sample/slideshow")) {
            for (int i = 0; i < 64; i++) {
                BufferedImage slide = assets.image(ClsAssets.NAMESPACE + ":slideshow_" + i + ".png");
                if (slide != null) slides.add(slide);
            }
        }
        if (elements.isEmpty() && factories.isEmpty()) throw invalid("no valid render elements");
    }

    private void readLanguage(String language) throws IOException {
        String file = assets.text(ClsAssets.NAMESPACE, "lang/" + language + ".lang");
        if (file == null) return;
        file.lines().filter(line -> !line.stripLeading().startsWith("#")).forEach(line -> {
            int equals = line.indexOf('=');
            if (equals > 0) translations.put(line.substring(0, equals).strip(), line.substring(equals + 1));
        });
    }

    private void readFunctions(JsonElement definition) {
        if (definition == null || !definition.isJsonObject()) return;
        for (var entry : definition.getAsJsonObject().entrySet()) {
            try {
                var match = SIGNATURE.matcher(entry.getKey());
                if (!match.matches()) throw invalid("invalid function declaration");
                List<String> params = new ArrayList<>();
                if (!match.group(2).isBlank()) {
                    for (String param : match.group(2).split(",")) {
                        String[] parts = param.strip().split("\\s+");
                        String name = parts[parts.length - 1];
                        if (!name.matches("[a-zA-Z_]\\w*") || params.contains(name) || params.size() == 32) {
                            throw invalid("invalid function parameter");
                        }
                        params.add(name);
                    }
                }
                functions.put(match.group(1), new ClsExpression.Function(List.copyOf(params), expression(entry.getValue())));
            } catch (IllegalArgumentException error) {
                warn(error);
            }
        }
    }

    private Map<String, ClsExpression> expressions(JsonElement data) {
        Map<String, ClsExpression> result = new LinkedHashMap<>();
        if (data == null || !data.isJsonObject()) return result;
        for (var entry : data.getAsJsonObject().entrySet()) {
            try {
                result.put(entry.getKey(), expression(entry.getValue()));
            } catch (IllegalArgumentException error) {
                warn(error);
            }
        }
        return result;
    }

    private void readElements(JsonElement data, List<Element> target) {
        if (data == null || !data.isJsonArray()) return;
        int count = 0;
        for (JsonElement value : data.getAsJsonArray()) {
            if (++count > MAX_ELEMENTS) break;
            try {
                target.add(element(value));
            } catch (IOException | IllegalArgumentException | IllegalStateException error) {
                warn(error);
            }
        }
    }

    private Element element(JsonElement value) throws IOException {
        if (value == null) throw invalid("missing render");
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            String ref = value.getAsString();
            String resource = reference(assets, "image", ref);
            if (resource == null) throw new IOException("missing render " + ref);
            value = readJson(resource);
        }
        JsonObject wrapper = value.getAsJsonObject();
        if (wrapper.has("parent")) return new Element(wrapper, ALWAYS, assets, fonts);
        return new Element(object(wrapper, "image"), expression(wrapper, "should_render", ALWAYS), assets, fonts);
    }

    private static String reference(ClsAssets assets, String folder, String name) throws IOException {
        String namespace = ClsAssets.NAMESPACE;
        int colon = name.indexOf(':');
        if (colon >= 0) {
            namespace = name.substring(0, colon);
            name = name.substring(colon + 1);
        }
        String result = assets.text(namespace, folder + "/" + name + ".json");
        if (result == null && colon < 0 && name.indexOf('/') >= 0) {
            int slash = name.indexOf('/');
            result = assets.text(name.substring(0, slash), folder + "/" + name.substring(slash + 1) + ".json");
        }
        return result;
    }

    boolean draw(BufferedImage frame, int width, int height, int scale, ClsSplash.Progress progress) {
        Map<String, Object> env = new HashMap<>();
        env.put("screen_width", (long) width);
        env.put("screen_height", (long) height);
        env.put("status", progress.status());
        env.put("sub_status", progress.subStatus());
        env.put("percentage", progress.percentage());
        env.put("time", progress.seconds());
        env.put("is_reloading", false);
        evaluate(variables, env);
        Graphics2D g = frame.createGraphics();
        try {
            g.setColor(background);
            g.fillRect(0, 0, frame.getWidth(), frame.getHeight());
            g.scale(scale, scale);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            if (!slides.isEmpty()) {
                int index = (int) (progress.seconds() / 4) % slides.size();
                g.drawImage(slides.get(index), 0, 0, width, height, null);
            }
            int valid = 0;
            for (Element element : elements) {
                if (drawElement(g, element, env, width, height)) valid++;
            }
            for (Factory factory : factories) {
                if (drawFactory(g, factory, env, width, height)) valid++;
            }
            return valid > 0;
        } finally {
            g.dispose();
        }
    }

    private boolean drawFactory(Graphics2D g, Factory factory, Map<String, Object> env, int width, int height) {
        try {
            Object change = value(factory.change, env);
            if (!Objects.equals(change, factory.previous)) {
                Map<String, Object> context = new HashMap<>(env);
                evaluate(factory.kept, context);
                context.keySet().retainAll(factory.kept.keySet());
                History item = new History(factory, context, factory.count++);
                if (history.size() == MAX_HISTORY) history.removeFirst().owner.entries.removeFirst();
                history.addLast(item);
                factory.entries.addLast(item);
                factory.previous = change;
            }
            boolean valid = false;
            for (History item : factory.entries) {
                Map<String, Object> context = new HashMap<>(env);
                context.putAll(item.saved);
                context.put("factory_index", item.index);
                context.put("factory_count", factory.count);
                evaluate(factory.locals, context);
                valid |= drawElement(g, factory.element, context, width, height);
            }
            return valid || factory.entries.isEmpty();
        } catch (IllegalArgumentException error) {
            warn(error);
            return false;
        }
    }

    private boolean drawElement(Graphics2D g, Element item, Map<String, Object> env, int screenW, int screenH) {
        try {
            if (!truth(value(item.wrapperCondition, env)) || !truth(value(item.condition, env))) return true;
            long argb = number(value(item.colour, env)).longValue();
            int color = (int) argb;
            if (!item.explicitAlpha && argb >= 0 && argb <= 0xffffff) color |= 0xff000000;
            int x = coordinate(item.positionAnchor.x * screenW + dimension(item.position.x, env));
            int y = coordinate(item.positionAnchor.y * screenH + dimension(item.position.y, env));
            if (item.text != null) {
                String text = ClsExpression.string(value(item.text, env));
                x -= coordinate(item.offsetAnchor.x * item.font.width(g, text));
                y -= coordinate(item.offsetAnchor.y * ClsFont.HEIGHT);
                item.font.draw(g, text, x, y, color, truth(value(item.shadow, env)));
            } else {
                int w = coordinate(dimension(item.position.width, env));
                int h = coordinate(dimension(item.position.height, env));
                double u = dimension(item.uv.x, env);
                double v = dimension(item.uv.y, env);
                int iw = item.image.getWidth();
                int ih = item.image.getHeight();
                int u1 = coordinate(u * iw);
                int v1 = coordinate(v * ih);
                int u2 = coordinate((u + dimension(item.uv.width, env)) * iw);
                int v2 = coordinate((v + dimension(item.uv.height, env)) * ih);
                x -= coordinate(item.offsetAnchor.x * w);
                y -= coordinate(item.offsetAnchor.y * h);
                if (w > 0 && h > 0 && u1 != u2 && v1 != v2 && color >>> 24 != 0) {
                    g.drawImage(tintedImage(item.image, color), x, y, x + w, y + h, u1, v1, u2, v2, null);
                }
            }
            return true;
        } catch (IllegalArgumentException error) {
            warn(error);
            return false;
        }
    }

    private static int coordinate(double value) {
        return (int) Math.round(Math.clamp(value, -1_000_000, 1_000_000));
    }

    private double dimension(ClsExpression expression, Map<String, Object> env) {
        return number(value(expression, env)).doubleValue();
    }

    private Object value(ClsExpression expression, Map<String, Object> env) {
        return expression.evaluate(env, functions, builtins);
    }

    private void evaluate(Map<String, ClsExpression> definitions, Map<String, Object> env) {
        for (var entry : definitions.entrySet()) {
            try {
                env.put(entry.getKey(), value(entry.getValue(), env));
            } catch (IllegalArgumentException error) {
                env.remove(entry.getKey());
                warn(error);
            }
        }
    }

    private Object builtin(String name, List<Object> args) {
        int arity = switch (name) {
            case "memory_used", "memory_max", "memory_free", "memory_total", "has_tips", "tip_count", "generate_seed" -> 0;
            case "tip", "tips", "translate", "floor", "ceil", "round", "abs", "sqrt", "sin", "cos", "log" -> 1;
            case "min", "max", "pow" -> 2;
            case "random_int", "clamp" -> 3;
            default -> throw invalid("unknown function " + name);
        };
        if (args.size() != arity) throw invalid("wrong arity for " + name);
        Runtime runtime = Runtime.getRuntime();
        return switch (name) {
            case "memory_used" -> (runtime.totalMemory() - runtime.freeMemory()) / 1_048_576L;
            case "memory_max" -> runtime.maxMemory() / 1_048_576L;
            case "memory_free" -> runtime.freeMemory() / 1_048_576L;
            case "memory_total" -> runtime.totalMemory() / 1_048_576L;
            case "has_tips" -> !tips.isEmpty();
            case "tip_count" -> (long) tips.size();
            case "tip", "tips" -> tips.isEmpty() ? "" : tips.get(Math.floorMod(number(args.get(0)).longValue(), tips.size()));
            case "generate_seed" -> seed;
            case "translate" -> translations.getOrDefault(ClsExpression.string(args.get(0)), ClsExpression.string(args.get(0)));
            case "random_int" -> {
                int bound = number(args.get(2)).intValue();
                yield bound <= 0 ? 0L : (long) new Random(number(args.get(0)).longValue()
                        ^ Long.rotateLeft(number(args.get(1)).longValue() * 0x9e3779b97f4a7c15L, 21)).nextInt(bound);
            }
            default -> math(name, args);
        };
    }

    private static Number math(String name, List<Object> args) {
        Number first = number(args.get(0));
        Number second = args.size() > 1 ? number(args.get(1)) : 0L;
        double x = first.doubleValue();
        double y = second.doubleValue();
        return switch (name) {
            case "floor" -> (long) Math.floor(x);
            case "ceil" -> (long) Math.ceil(x);
            case "round" -> Math.round(x);
            case "abs" -> first instanceof Long ? (Number) Math.abs(first.longValue()) : Math.abs(x);
            case "min" -> first instanceof Long && second instanceof Long ? (Number) Math.min(first.longValue(), second.longValue()) : Math.min(x, y);
            case "max" -> first instanceof Long && second instanceof Long ? (Number) Math.max(first.longValue(), second.longValue()) : Math.max(x, y);
            case "pow" -> number(Math.pow(x, y));
            case "sqrt" -> number(Math.sqrt(x));
            case "sin" -> Math.sin(x);
            case "cos" -> Math.cos(x);
            case "log" -> number(Math.log(x));
            case "clamp" -> Math.clamp(x, y, number(args.get(2)).doubleValue());
            default -> throw invalid("unknown math function");
        };
    }

    private void warn(Exception error) {
        if (warnings++ < 8) System.out.println("[Facet] FACET_LOADING_SCREEN cls element skipped: " + error.getMessage());
    }

    private static JsonObject object(JsonObject data, String key) {
        JsonElement value = data.get(key);
        return value == null ? new JsonObject() : value.getAsJsonObject();
    }

    private static String property(JsonObject data, String key, String fallback) {
        JsonElement value = data.get(key);
        return value == null ? fallback : value.getAsString();
    }

    private static ClsExpression expression(JsonObject object, String key, ClsExpression fallback) {
        return object.has(key) ? expression(object.get(key)) : fallback;
    }

    private static ClsExpression expression(JsonElement data) {
        if (!data.isJsonPrimitive()) throw invalid("invalid expression field");
        JsonPrimitive primitive = data.getAsJsonPrimitive();
        if (primitive.isBoolean()) return ClsExpression.literal(primitive.getAsBoolean());
        return ClsExpression.compile(primitive.getAsString());
    }

    static JsonElement readJson(String source) throws IOException {
        try (JsonReader reader = new JsonReader(new StringReader(source))) {
            JsonElement json = readJson(reader, 1, new int[] {4096});
            if (reader.peek() != JsonToken.END_DOCUMENT) throw invalid("trailing JSON");
            return json;
        }
    }

    private static JsonElement readJson(JsonReader reader, int depth, int[] remaining) throws IOException {
        if (depth > 24 || --remaining[0] < 0) throw invalid("JSON structure limit");
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                JsonObject object = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) object.add(reader.nextName(), readJson(reader, depth + 1, remaining));
                reader.endObject();
                yield object;
            }
            case BEGIN_ARRAY -> {
                JsonArray array = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) array.add(readJson(reader, depth + 1, remaining));
                reader.endArray();
                yield array;
            }
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case NUMBER -> new JsonPrimitive(new java.math.BigDecimal(reader.nextString()));
            case STRING -> new JsonPrimitive(reader.nextString());
            case NULL -> {
                reader.nextNull();
                yield JsonNull.INSTANCE;
            }
            default -> throw invalid("unexpected JSON token");
        };
    }

    private static final String PRESET = """
            {"renders":[{"parent":"builtin/text","text":"status + '  ' + floor(percentage*100) + '%'",
            "position_type":"CENTER","position":{"y":-8}},
            {"parent":"builtin/text","text":"sub_status","position_type":"CENTER","position":{"y":8}}]}
            """;

    private static final String SCROLLING = """
            [{"parent":"builtin/change","change":"status + ' ' + sub_status",
            "kept_variables":{"label":"status + ' ' + sub_status"},
            "to_create":{"should_render":"factory_count - factory_index <= 8",
            "image":{"parent":"builtin/text","text":"label","position_type":"BOTTOM_LEFT",
            "position":{"x":8,"y":"(factory_index - factory_count)*10"}}}}]
            """;
}
