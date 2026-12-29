package org.soutalab.facet.forge.splash.cls;

import static org.soutalab.facet.forge.splash.cls.ClsExpression.invalid;
import static org.soutalab.facet.forge.splash.cls.ClsExpression.number;
import static org.soutalab.facet.forge.splash.cls.ClsExpression.truth;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.RescaleOp;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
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
    private static final int MAX_CONFIG_PARENTS = 8;
    private static final Pattern SIGNATURE = Pattern.compile("([a-zA-Z_]\\w*)\\(([^()]*)\\)");
    private static final Pattern IS_RELOADING = Pattern.compile("\\bis_reloading\\b");
    private static final Pattern PARAMETER_NAME = Pattern.compile("[a-zA-Z_]\\w*");
    private static final Pattern EXPLICIT_ALPHA_COLOUR = Pattern.compile("0[xX][0-9a-fA-F]{8}");
    private static final ClsExpression ALWAYS = ClsExpression.literal(true);
    private static final ClsExpression NEVER = ClsExpression.literal(false);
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
        final ClsExpression destroy;
        final Map<String, ClsExpression> locals;
        final Map<String, ClsExpression> kept;
        final List<Element> elements;
        final ArrayDeque<History> entries = new ArrayDeque<>();
        Object previous;
        long count;

        Factory(ClsExpression change, ClsExpression destroy, Map<String, ClsExpression> locals,
                Map<String, ClsExpression> kept, List<Element> elements) {
            this.change = change;
            this.destroy = destroy;
            this.locals = locals;
            this.kept = kept;
            this.elements = elements;
        }
    }

    private static final class Element {
        final Anchor positionAnchor;
        final Anchor offsetAnchor;
        final Rect position;
        final Rect uv;
        final ClsExpression condition;
        final List<ClsExpression> wrapperConditions;
        final ClsExpression colour;
        final boolean explicitAlpha;
        final ClsExpression text;
        final ClsExpression textScale;
        final ClsExpression shadow;
        final BufferedImage image;
        final List<BufferedImage> slides;
        final ClsExpression frame;
        final ClsFont font;

        Element(JsonObject data, List<ClsExpression> wrapperConditions, ClsAssets assets,
                Map<String, ClsFont> fonts) throws IOException {
            String parent = property(data, "parent", "");
            boolean isText = switch (parent) {
                case "builtin/text" -> true;
                case "builtin/image", "builtin/slideshow" -> false;
                default -> throw invalid("unsupported render parent");
            };
            boolean isSlideshow = parent.equals("builtin/slideshow");
            positionAnchor = Anchor.valueOf(property(data, "position_type", "TOP_LEFT"));
            offsetAnchor = Anchor.valueOf(property(data, "offset_pos", positionAnchor.name()));
            this.wrapperConditions = wrapperConditions;
            condition = expression(data, "should_render", ALWAYS);
            colour = expression(data, "colour", WHITE);
            explicitAlpha = explicitAlpha(property(data, "colour", ""));
            text = isText ? expression(data, "text", ClsExpression.literal("")) : null;
            textScale = isText ? expression(data, "scale", ONE) : ONE;
            shadow = expression(data, "shadow", ALWAYS);
            String id = property(data, "image", isText ? ClsAssets.DEFAULT_FONT : "");
            // A slideshow inherits the image fields except loop:
            // every '#' in the pattern takes the slide index, slides
            // load in index order until the first missing one (a
            // missing index 0 is skipped, not the end), and frame
            // selects the slide instead of a GIF frame.
            frame = isSlideshow ? expression(data, "frame", ClsExpression.compile("time")) : null;
            if (isSlideshow) {
                List<BufferedImage> loaded = new ArrayList<>();
                for (int index = 0; index <= 999; index++) {
                    BufferedImage slide = assets.image(id.replace("#", Integer.toString(index)));
                    if (slide == null) {
                        if (index == 0 && id.contains("#")) continue;
                        break;
                    }
                    loaded.add(slide);
                    if (!id.contains("#")) break;
                }
                if (loaded.isEmpty()) throw new IOException("missing slideshow image " + id);
                slides = List.copyOf(loaded);
                image = slides.get(0);
            } else {
                slides = null;
                image = isText ? null : assets.image(id);
                if (!isText && image == null) throw new IOException("missing image " + id);
            }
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
    private final Map<String, ClsExpression> variables = new LinkedHashMap<>();
    private final Map<String, ClsExpression> constants = new LinkedHashMap<>();
    private Map<String, Object> constantValues;
    private final Map<String, Map<Integer, ClsExpression.Function>> functions = new HashMap<>();
    private final Map<String, ClsFont> fonts = new HashMap<>();
    private final List<String> tips;
    private final Map<String, String> translations = new HashMap<>();
    private final ClsExpression.Builtins builtins = this::builtin;
    private final long seed = ThreadLocalRandom.current().nextLong();
    private final Color background;
    private final List<BufferedImage> slides = new ArrayList<>();
    private int warnings;
    private boolean warnedIsReloading;

    static ClsScreen load(ClsAssets assets, ClsSettings settings, String language) throws IOException {
        String root = settings.root();
        if (root.equals("builtin/random")) {
            if (settings.random().isEmpty()) root = "sample/default";
            else root = settings.random().get(ThreadLocalRandom.current().nextInt(settings.random().size()));
        }
        JsonObject data;
        String rootIdentity = null;
        if (List.of("sample/default", "sample/white", "sample/scrolling", "sample/slideshow").contains(root)) {
            data = readJson(PRESET).getAsJsonObject();
            if (root.equals("sample/scrolling")) {
                data.add("factories", readJson(SCROLLING));
            }
        } else {
            Resolved resolved = root.startsWith("config/")
                    ? resolved(assets, ClsAssets.NAMESPACE, "config/" + root.substring(7) + ".json")
                    : resolveReference(assets, "config", root);
            if (resolved == null) throw new IOException("missing screen " + root);
            rootIdentity = resolved.identity();
            data = readJson(resolved.text()).getAsJsonObject();
        }
        return new ClsScreen(assets, data, root, rootIdentity, language);
    }

    private ClsScreen(ClsAssets assets, JsonObject data, String root, String rootIdentity,
            String language) throws IOException {
        this.assets = assets;
        boolean white = root.equals("sample/white");
        this.background = white ? Color.WHITE : Color.BLACK;
        if (white) {
            data.getAsJsonArray("renders").get(0).getAsJsonObject().addProperty("colour", "0xff222222");
        }
        checkIsReloading(data);
        Set<String> seen = new HashSet<>();
        if (rootIdentity != null) seen.add(rootIdentity);
        data = mergeConfigParent(data, seen, 0);
        readDefinitions(data.get("constants"), true);
        readDefinitions(data.get("variables"), false);
        readFunctions(data.get("functions"));
        String tipFile;
        try {
            tipFile = assets.config("customloadingscreen_tips.txt");
        } catch (IOException error) {
            warn("optional file customloadingscreen_tips.txt ignored: " + error.getMessage());
            tipFile = null;
        }
        this.tips = tipFile == null ? List.of() : parseTips(tipFile);
        readLanguage("en_us");
        if (language != null && !language.equals("en_us") && language.matches("[a-zA-Z0-9_]+")) readLanguage(language);

        readElements(data.get("renders"), elements);
        JsonElement factoriesJson = data.get("factories");
        if (factoriesJson != null && factoriesJson.isJsonArray()) {
            int factoryCount = 0;
            for (JsonElement item : factoriesJson.getAsJsonArray()) {
                if (++factoryCount > MAX_ELEMENTS) {
                    warn("factory list exceeds cap of " + MAX_ELEMENTS + "; extra entries ignored");
                    break;
                }
                try {
                    JsonObject factory = factoryObject(item);
                    String parent = property(factory, "parent", "");
                    if (!parent.equals("builtin/change")) {
                        warn("unsupported factory parent: " + parent);
                        continue;
                    }
                    factories.add(new Factory(expression(factory, "change", ALWAYS),
                            expression(factory, "should_destroy", NEVER), expressions(factory.get("variables")),
                            expressions(factory.get("kept_variables")), factoryElements(factory.get("to_create"))));
                } catch (IOException | IllegalArgumentException | IllegalStateException
                         | UnsupportedOperationException error) {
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

    private void readLanguage(String language) {
        String file;
        try {
            file = assets.text(ClsAssets.NAMESPACE, "lang/" + language + ".lang");
        } catch (IOException error) {
            warn("optional file " + language + ".lang ignored: " + error.getMessage());
            return;
        }
        if (file == null) return;
        translations.putAll(parseTranslations(file));
    }

    /**
     * Parses {@code .lang} lines, skipping {@code #} comment lines. Only
     * ASCII whitespace is stripped around a key: {@code String.strip} also
     * removes Unicode whitespace and the U+001C-U+001F separators, so an
     * em-space or separator-padded key was stored canonical and a padded
     * comment line was treated as a comment, instead of the pad being kept
     * so the key misses.
     */
    static Map<String, String> parseTranslations(String file) {
        Map<String, String> parsed = new HashMap<>();
        file.lines().filter(line -> !asciiStripLeading(line).startsWith("#")).forEach(line -> {
            int equals = line.indexOf('=');
            if (equals > 0) parsed.put(asciiStrip(line.substring(0, equals)), line.substring(equals + 1));
        });
        return parsed;
    }

    static String asciiStrip(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isAsciiWhitespace(text.charAt(start))) start++;
        while (end > start && isAsciiWhitespace(text.charAt(end - 1))) end--;
        return text.substring(start, end);
    }

    private static String asciiStripLeading(String text) {
        int start = 0;
        while (start < text.length() && isAsciiWhitespace(text.charAt(start))) start++;
        return text.substring(start);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\f' || c == '\r';
    }

    /**
     * Parses {@code customloadingscreen_tips.txt} lines, skipping blank and
     * {@code #} comment lines. Only ASCII whitespace is stripped around a
     * tip: {@code String.strip} also removes Unicode whitespace and the
     * U+001C-U+001F separators, so an em-space or separator-padded tip was
     * shown canonical and a padded comment line was dropped as a comment,
     * instead of the pad being kept.
     */
    static List<String> parseTips(String tipFile) {
        return tipFile.lines().map(ClsScreen::asciiStrip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#")).limit(2048).toList();
    }

    /**
     * Parses a function signature's parameter list, keeping the last
     * ASCII-whitespace-separated word of each parameter as its name. Only
     * ASCII whitespace is stripped around a parameter: {@code String.strip}
     * and {@code String.isBlank} also treat Unicode whitespace and the
     * U+001C-U+001F separators as blank, so an em-space or separator-padded
     * parameter name was accepted canonical and a Unicode-only parameter
     * list was accepted as zero parameters, instead of refusing.
     */
    static List<String> parseFunctionParams(String declaration) {
        List<String> params = new ArrayList<>();
        // Scan the declaration in place instead of splitting it into a
        // parameter array, stripping a copy of each parameter, and
        // splitting that copy again just to keep its last word: only the
        // name itself is cut out. The rulings are the split form's
        // exactly. An ASCII-blank declaration is zero parameters, while a
        // declaration of commas alone is also zero (the limit-0 split
        // dropped every trailing empty segment), but an empty or blank
        // segment anywhere else refuses, as does a duplicate, a 33rd
        // parameter, or a last word that is not an ASCII identifier.
        // The separator set is the same ASCII whitespace the strip uses,
        // which is also exactly what the old \s+ pattern matched.
        int end = declaration.length();
        boolean blank = true;
        for (int i = 0; i < end; i++) {
            if (!isAsciiWhitespace(declaration.charAt(i))) {
                blank = false;
                break;
            }
        }
        if (blank) {
            return params;
        }
        while (end > 0 && declaration.charAt(end - 1) == ',') {
            end--;
        }
        int segmentStart = 0;
        while (segmentStart < end) {
            int segmentEnd = declaration.indexOf(',', segmentStart);
            if (segmentEnd < 0 || segmentEnd > end) {
                segmentEnd = end;
            }
            int start = segmentStart;
            int stop = segmentEnd;
            while (start < stop && isAsciiWhitespace(declaration.charAt(start))) {
                start++;
            }
            while (stop > start && isAsciiWhitespace(declaration.charAt(stop - 1))) {
                stop--;
            }
            int nameStart = start;
            for (int i = stop - 1; i > start; i--) {
                if (isAsciiWhitespace(declaration.charAt(i))) {
                    nameStart = i + 1;
                    break;
                }
            }
            String name = declaration.substring(nameStart, stop);
            if (!PARAMETER_NAME.matcher(name).matches() || params.contains(name) || params.size() == 32) {
                throw invalid("invalid function parameter");
            }
            params.add(name);
            segmentStart = segmentEnd + 1;
        }
        return params;
    }

    static boolean explicitAlpha(String colour) {
        return EXPLICIT_ALPHA_COLOUR.matcher(asciiStrip(colour).replace("_", "")).matches();
    }

    private void readFunctions(JsonElement definition) {
        if (definition == null || !definition.isJsonObject()) return;
        for (var entry : definition.getAsJsonObject().entrySet()) {
            try {
                var match = SIGNATURE.matcher(entry.getKey());
                if (!match.matches()) throw invalid("invalid function declaration");
                List<String> params = parseFunctionParams(match.group(2));
                functions.computeIfAbsent(match.group(1), name -> new HashMap<>())
                        .put(params.size(), new ClsExpression.Function(List.copyOf(params), expression(entry.getValue())));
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

    /**
     * Reads a config {@code constants} or {@code variables} block. A
     * {@code constant }, {@code const } or {@code variable } name prefix
     * swaps the kind the block would otherwise give the entry, so the
     * declared name is the part after the prefix. A prefixed entry whose
     * remaining name is not an identifier the expression parser can read
     * (its Java-identifier grammar, minus the {@code true}/{@code false}
     * literals) is named in a warning and skipped instead of being stored
     * under a name no expression can read.
     */
    private void readDefinitions(JsonElement data, boolean constantBlock) {
        if (data == null || !data.isJsonObject()) return;
        for (var entry : data.getAsJsonObject().entrySet()) {
            String key = entry.getKey();
            boolean constant = constantBlock;
            String name = key;
            if (key.startsWith("constant ")) {
                constant = true;
                name = key.substring("constant ".length());
            } else if (key.startsWith("const ")) {
                constant = true;
                name = key.substring("const ".length());
            } else if (key.startsWith("variable ")) {
                constant = false;
                name = key.substring("variable ".length());
            }
            if (!name.equals(key) && !isExpressionIdentifier(name)) {
                warn("invalid definition name: " + key);
                continue;
            }
            try {
                (constant ? constants : variables).put(name, expression(entry.getValue()));
            } catch (IllegalArgumentException error) {
                warn(error);
            }
        }
    }

    /** The {@code ClsExpression} identifier grammar, minus its boolean literals. */
    private static boolean isExpressionIdentifier(String name) {
        if (name.isEmpty() || name.equals("true") || name.equals("false")
                || !Character.isJavaIdentifierStart(name.charAt(0))) {
            return false;
        }
        for (int i = 1; i < name.length(); i++) {
            if (!Character.isJavaIdentifierPart(name.charAt(i))) return false;
        }
        return true;
    }

    private void readElements(JsonElement data, List<Element> target) {
        if (data == null || !data.isJsonArray()) return;
        int count = 0;
        for (JsonElement value : data.getAsJsonArray()) {
            if (++count > MAX_ELEMENTS) {
                warn("render list exceeds cap of " + MAX_ELEMENTS + "; extra entries ignored");
                break;
            }
            try {
                target.add(element(value));
            } catch (IOException | IllegalArgumentException | IllegalStateException
                     | UnsupportedOperationException error) {
                warn(error);
            }
        }
    }

    /**
     * Reads one render entry: an inline Render, a RenderingPart wrapper
     * whose {@code image} is a Render or a reference string, or a
     * reference string itself. A {@code renders} or factory
     * {@code to_create} entry string is a RenderingPart reference and
     * resolves under the {@code imagemeta} folder, falling back to the
     * {@code image} folder for the documented direct Render reference;
     * a wrapper's {@code image} string is a Render reference and
     * resolves under {@code image} only. Bare, namespaced and
     * namespace/slash forms take the same route as factory references;
     * a referenced file may hold a Render, a RenderingPart, or another
     * reference string of the same kind. A file found under
     * {@code imagemeta} is the element even when it then fails to read:
     * the {@code image} fallback is for a missing RenderingPart file,
     * never a mask for a broken one. The chain is capped and cycles
     * are refused by the source file actually read, so alias spellings
     * of one file cannot loop. Every wrapper {@code should_render}
     * along the way applies, outermost first. A missing or invalid
     * reference throws, naming the reference, and the caller warns and
     * skips just that element.
     */
    private Element element(JsonElement value) throws IOException {
        return element(value, List.of(), new HashSet<>(), null, true, new HashSet<>());
    }

    private Element element(JsonElement value, List<ClsExpression> conditions,
            Set<String> seen, String lastRef, boolean partReference,
            Set<String> parentSeen) throws IOException {
        if (value == null) throw invalid("missing render");
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            String ref = value.getAsString();
            if (seen.size() >= MAX_CONFIG_PARENTS) {
                throw invalid("render reference cycle or chain too deep: " + ref);
            }
            Resolved resolved;
            try {
                resolved = partReference ? resolvePartReference(ref)
                        : resolveReference(assets, "image", ref);
            } catch (IOException | RuntimeException error) {
                throw new IOException("render reference " + ref + " ignored: " + error.getMessage(), error);
            }
            if (resolved == null) throw new IOException("missing render " + ref);
            if (!seen.add(resolved.identity())) {
                throw invalid("render reference cycle or chain too deep: " + ref);
            }
            JsonElement referenced;
            try {
                referenced = readJson(resolved.text());
            } catch (IOException | RuntimeException error) {
                throw new IOException("render reference " + ref + " ignored: " + error.getMessage(), error);
            }
            checkIsReloading(referenced);
            try {
                return element(referenced, conditions, seen, ref, partReference, parentSeen);
            } catch (IOException | RuntimeException error) {
                String message = error.getMessage();
                if (message != null && (message.startsWith("render reference ")
                        || message.startsWith("missing render "))) {
                    throw error;
                }
                throw new IOException("render reference " + ref + " ignored: " + message, error);
            }
        }
        JsonObject wrapper;
        try {
            wrapper = value.getAsJsonObject();
        } catch (RuntimeException error) {
            if (lastRef == null) throw error;
            throw new IOException("render reference " + lastRef + " ignored: " + error.getMessage(), error);
        }
        if (wrapper.has("parent")) {
            JsonElement parent = wrapper.get("parent");
            if (!parent.isJsonPrimitive() || !parent.getAsJsonPrimitive().isString()) {
                throw invalid("invalid parent field");
            }
            {
                String ref = parent.getAsString();
                if (ref.equals("builtin/panorama")) {
                    throw invalid("unsupported render parent: " + ref);
                }
                if (!ref.equals("builtin/text") && !ref.equals("builtin/image")
                        && !ref.equals("builtin/slideshow")) {
                    // A copy: the merged element's own image may reuse a
                    // file already in this parent chain without cycling.
                    return element(inheritParent(wrapper, parentSeen), conditions, seen,
                            lastRef, partReference, new HashSet<>(parentSeen));
                }
            }
            return new Element(wrapper, conditions, assets, fonts);
        }
        List<ClsExpression> nested = new ArrayList<>(conditions);
        nested.add(expression(wrapper, "should_render", ALWAYS));
        JsonElement image = wrapper.get("image");
        if (image != null && image.isJsonPrimitive() && image.getAsJsonPrimitive().isString()) {
            return element(image, nested, seen, lastRef, false, new HashSet<>(parentSeen));
        }
        if (image != null && image.isJsonObject()
                && image.getAsJsonObject().has("parent")) {
            // A wrapper's inline Render may itself inherit through a
            // parent reference; other inline forms keep the direct
            // route below exactly as before.
            return element(image, nested, seen, lastRef, false, new HashSet<>(parentSeen));
        }
        return new Element(object(wrapper, "image"), nested, assets, fonts);
    }

    /**
     * Merges a {@code parent} reference: a RenderingPart's parent
     * names another RenderingPart (resolved under {@code imagemeta})
     * and a Render's parent references another Render (under
     * {@code image}), whose fields are inherited. Parent fields come
     * first and the child overrides same names, nested objects such
     * as {@code position} merging field by field, so a child that
     * only moves {@code position.y} keeps the parent's x and size.
     * The parent may itself declare a parent, or its file may hold
     * another reference string; the chain keeps the reference cap
     * and cycles are refused by the source file actually read. A
     * missing or invalid parent throws naming the reference, and the
     * caller warns and skips just that element.
     */
    private JsonObject inheritParent(JsonObject child, Set<String> parentSeen)
            throws IOException {
        String ref = child.get("parent").getAsString();
        if (parentSeen.size() >= MAX_CONFIG_PARENTS) {
            throw invalid("parent reference cycle or chain too deep: " + ref);
        }
        Resolved resolved;
        try {
            resolved = resolvePartReference(ref);
        } catch (IOException | RuntimeException error) {
            throw new IOException("parent reference " + ref + " ignored: "
                    + error.getMessage(), error);
        }
        if (resolved == null) throw new IOException("missing parent " + ref);
        if (!parentSeen.add(resolved.identity())) {
            throw invalid("parent reference cycle or chain too deep: " + ref);
        }
        JsonElement parentData;
        try {
            parentData = readJson(resolved.text());
        } catch (IOException | RuntimeException error) {
            throw new IOException("parent reference " + ref + " ignored: "
                    + error.getMessage(), error);
        }
        checkIsReloading(parentData);
        JsonObject parent;
        if (parentData.isJsonPrimitive() && parentData.getAsJsonPrimitive().isString()) {
            String aliasRef = parentData.getAsString();
            if (aliasRef.equals("builtin/panorama")) {
                throw new IOException("parent reference " + ref
                        + " ignored: unsupported render parent: " + aliasRef);
            }
            JsonObject alias = new JsonObject();
            alias.add("parent", parentData);
            // An alias naming a builtin type is the type itself,
            // with the child's fields supplying the rest; only a
            // reference to another file recurses.
            parent = aliasRef.equals("builtin/text") || aliasRef.equals("builtin/image")
                            || aliasRef.equals("builtin/slideshow") ? alias
                    : inheritParent(alias, parentSeen);
        } else if (parentData.isJsonObject()) {
            parent = parentData.getAsJsonObject();
            JsonElement grandparent = parent.get("parent");
            if (grandparent != null) {
                // Validate here, while the referenced file's name is
                // still in scope: copying an invalid grandparent into
                // the merged object would warn generically later,
                // without naming the file the child referenced.
                if (!grandparent.isJsonPrimitive()
                        || !grandparent.getAsJsonPrimitive().isString()) {
                    throw new IOException("parent reference " + ref
                            + " ignored: invalid parent field");
                }
                String grandparentRef = grandparent.getAsString();
                if (grandparentRef.equals("builtin/panorama")) {
                    throw new IOException("parent reference " + ref
                            + " ignored: unsupported render parent: "
                            + grandparentRef);
                }
                if (!grandparentRef.startsWith("builtin/")) {
                    parent = inheritParent(parent, parentSeen);
                }
            }
        } else {
            throw new IOException("parent reference " + ref + " ignored: not an element");
        }
        JsonObject merged = new JsonObject();
        for (var entry : parent.entrySet()) merged.add(entry.getKey(), entry.getValue());
        for (var entry : child.entrySet()) {
            if (entry.getKey().equals("parent")) continue;
            merged.add(entry.getKey(),
                    mergeInherited(merged.get(entry.getKey()), entry.getValue()));
        }
        return merged;
    }

    /** Objects merge field by field at every depth; anything else, the child wins. */
    private static JsonElement mergeInherited(JsonElement parentValue, JsonElement childValue) {
        if (parentValue == null || !parentValue.isJsonObject() || !childValue.isJsonObject()) {
            return childValue;
        }
        JsonObject merged = new JsonObject();
        for (var entry : parentValue.getAsJsonObject().entrySet()) {
            merged.add(entry.getKey(), entry.getValue());
        }
        for (var entry : childValue.getAsJsonObject().entrySet()) {
            merged.add(entry.getKey(),
                    mergeInherited(merged.get(entry.getKey()), entry.getValue()));
        }
        return merged;
    }

    /**
     * Reads one {@code factories} entry: an inline Factory object, or a
     * reference string resolved under the {@code factory} folder (bare,
     * namespaced and namespace/slash forms, the same route as render
     * references) whose file holds the Factory. A referenced file may
     * itself hold a reference string; the chain is capped and cycles
     * are refused by the source file actually read, so alias spellings
     * of one file cannot loop. A missing or invalid reference throws,
     * naming the reference, and the caller warns and skips just that
     * entry, leaving the rest of the config to load.
     */
    private JsonObject factoryObject(JsonElement item) throws IOException {
        Set<String> seen = new HashSet<>();
        String lastRef = null;
        while (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
            String ref = item.getAsString();
            lastRef = ref;
            if (seen.size() >= MAX_CONFIG_PARENTS) {
                throw invalid("factory reference cycle or chain too deep: " + ref);
            }
            Resolved resolved;
            try {
                resolved = resolveReference(assets, "factory", ref);
            } catch (IOException | RuntimeException error) {
                throw new IOException("factory reference " + ref + " ignored: " + error.getMessage(), error);
            }
            if (resolved == null) throw new IOException("missing factory " + ref);
            if (!seen.add(resolved.identity())) {
                throw invalid("factory reference cycle or chain too deep: " + ref);
            }
            try {
                item = readJson(resolved.text());
            } catch (IOException | RuntimeException error) {
                throw new IOException("factory reference " + ref + " ignored: " + error.getMessage(), error);
            }
            checkIsReloading(item);
        }
        try {
            return item.getAsJsonObject();
        } catch (RuntimeException error) {
            if (lastRef == null) throw error;
            throw new IOException("factory reference " + lastRef + " ignored: " + error.getMessage(), error);
        }
    }

    /**
     * Reads a factory {@code to_create}: one RenderingPart, or an array
     * of them drawn in array order for each history item. Array entries
     * take the same element route as the single form, so a reference
     * string or a wrapper {@code should_render} works per entry. An
     * invalid entry is named in a warning and skipped instead of
     * losing the whole factory; an array with no valid entry, like a
     * missing or invalid single form, still refuses the factory. The
     * array keeps the render list's {@link #MAX_ELEMENTS} cap.
     */
    private List<Element> factoryElements(JsonElement value) throws IOException {
        if (value == null || !value.isJsonArray()) return List.of(element(value));
        List<Element> result = new ArrayList<>();
        int count = 0;
        for (JsonElement entry : value.getAsJsonArray()) {
            if (++count > MAX_ELEMENTS) {
                warn("to_create list exceeds cap of " + MAX_ELEMENTS + "; extra entries ignored");
                break;
            }
            try {
                result.add(element(entry));
            } catch (IOException | IllegalArgumentException | IllegalStateException
                     | UnsupportedOperationException error) {
                warn(error);
            }
        }
        if (result.isEmpty()) throw invalid("no valid to_create elements");
        return List.copyOf(result);
    }

    /**
     * Merges a config {@code parent} reference: the parent Config's
     * fields are added before the child's, so parent renders/factories
     * come first and a child constant/variable/function overrides a
     * same-named parent entry. Parents may themselves declare a parent.
     * A missing, invalid, cyclic or over-deep parent is named in a
     * warning and skipped, leaving the child config to load on its own
     * instead of the parent being silently ignored. Cycles are keyed
     * by the source file actually read, seeded with the root config,
     * so alias spellings of a config already in the chain
     * ({@code example}, {@code config/example},
     * {@code customloadingscreen:example},
     * {@code customloadingscreen:config/example} through the
     * config-dir strip fallback) are refused before merging instead
     * of duplicating its renders and factories.
     */
    private JsonObject mergeConfigParent(JsonObject data, Set<String> seen, int depth) {
        JsonElement parent = data.get("parent");
        if (parent == null) return data;
        if (!parent.isJsonPrimitive() || !parent.getAsJsonPrimitive().isString()) {
            warn("invalid config parent: " + parent);
            return withoutParent(data);
        }
        String ref = parent.getAsString();
        if (depth >= MAX_CONFIG_PARENTS) {
            warn("config parent cycle or chain too deep: " + ref);
            return withoutParent(data);
        }
        JsonObject parentData;
        try {
            Resolved resolved = configReference(ref);
            if (resolved == null) {
                warn("missing config parent: " + ref);
                return withoutParent(data);
            }
            if (!seen.add(resolved.identity())) {
                warn("config parent cycle or chain too deep: " + ref);
                return withoutParent(data);
            }
            parentData = readJson(resolved.text()).getAsJsonObject();
        } catch (IOException | RuntimeException error) {
            warn("config parent " + ref + " ignored: " + error.getMessage());
            return withoutParent(data);
        }
        checkIsReloading(parentData);
        JsonObject merged = mergeConfigParent(parentData, seen, depth + 1);
        for (var entry : data.entrySet()) {
            if (entry.getKey().equals("parent")) continue;
            merged.add(entry.getKey(), mergeField(merged.get(entry.getKey()), entry.getValue()));
        }
        return merged;
    }

    /** Parent array entries first; parent object entries first, child overriding. */
    private static JsonElement mergeField(JsonElement parentValue, JsonElement childValue) {
        if (parentValue != null && parentValue.isJsonArray() && childValue.isJsonArray()) {
            JsonArray merged = new JsonArray();
            merged.addAll(parentValue.getAsJsonArray());
            merged.addAll(childValue.getAsJsonArray());
            return merged;
        }
        if (parentValue != null && parentValue.isJsonObject() && childValue.isJsonObject()) {
            JsonObject merged = new JsonObject();
            for (var entry : parentValue.getAsJsonObject().entrySet()) {
                merged.add(entry.getKey(), entry.getValue());
            }
            for (var entry : childValue.getAsJsonObject().entrySet()) {
                merged.add(entry.getKey(), entry.getValue());
            }
            return merged;
        }
        return childValue;
    }

    private static JsonObject withoutParent(JsonObject data) {
        JsonObject copy = new JsonObject();
        for (var entry : data.entrySet()) {
            if (!entry.getKey().equals("parent")) copy.add(entry.getKey(), entry.getValue());
        }
        return copy;
    }

    /** A Config reference: {@code config/} and {@code sample/} prefixes, else the config folder. */
    private Resolved configReference(String ref) throws IOException {
        if (ref.startsWith("config/")) {
            return resolved(assets, ClsAssets.NAMESPACE,
                    "config/" + ref.substring("config/".length()) + ".json");
        }
        if (ref.startsWith("sample/")) {
            return resolved(assets, ClsAssets.NAMESPACE,
                    "sample/config/" + ref.substring("sample/".length()) + ".json");
        }
        return resolveReference(assets, "config", ref);
    }

    /** A resolved reference: the source file read, beside its text. */
    private record Resolved(String identity, String text) {}

    private static Resolved resolved(ClsAssets assets, String namespace, String path) throws IOException {
        // Identity is the source ClsAssets actually read, not the
        // lookup spelling: the config-dir strip fallback lets
        // customloadingscreen:config/example and example reach one
        // file under different lookup paths.
        ClsAssets.LocatedText found = assets.textLocated(namespace, path);
        return found == null ? null : new Resolved(found.source(), found.text());
    }

    private static Resolved resolveReference(ClsAssets assets, String folder, String name) throws IOException {
        String namespace = ClsAssets.NAMESPACE;
        int colon = name.indexOf(':');
        if (colon >= 0) {
            namespace = name.substring(0, colon);
            name = name.substring(colon + 1);
        }
        Resolved result = resolved(assets, namespace, folder + "/" + name + ".json");
        if (result == null && colon < 0 && name.indexOf('/') >= 0) {
            int slash = name.indexOf('/');
            result = resolved(assets, name.substring(0, slash),
                    folder + "/" + name.substring(slash + 1) + ".json");
        }
        return result;
    }

    /** A RenderingPart reference: {@code imagemeta} first, direct Render under {@code image} as fallback. */
    private Resolved resolvePartReference(String ref) throws IOException {
        Resolved resolved = resolveReference(assets, "imagemeta", ref);
        return resolved != null ? resolved : resolveReference(assets, "image", ref);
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
        bars = progress.bars();
        if (constantValues == null) {
            // Constants evaluate once, on the first frame so builtins and
            // functions resolve the same way they do for variables; a
            // constant that fails there is warned once and not retried.
            evaluate(constants, env);
            constantValues = new HashMap<>();
            for (String name : constants.keySet()) {
                if (env.containsKey(name)) constantValues.put(name, env.get(name));
            }
        } else {
            env.putAll(constantValues);
        }
        // A same-named variable must not move a constant, for later
        // variables in either declaration order or for the render.
        evaluate(variables, env, constantValues);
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
            for (Iterator<History> entries = factory.entries.iterator(); entries.hasNext();) {
                History item = entries.next();
                Map<String, Object> context = new HashMap<>(env);
                context.putAll(item.saved);
                context.put("factory_index", item.index);
                context.put("factory_count", factory.count);
                evaluate(factory.locals, context);
                // should_destroy is evaluated per element per frame in
                // the same context the element draws with; a destroyed
                // element leaves both the factory and the shared
                // history before it draws, and a failing expression
                // warns (capped) and keeps the element.
                boolean destroy;
                try {
                    destroy = truth(value(factory.destroy, context));
                } catch (IllegalArgumentException error) {
                    warn(error);
                    destroy = false;
                }
                if (destroy) {
                    entries.remove();
                    history.remove(item);
                    valid = true;
                    continue;
                }
                for (Element element : factory.elements) {
                    boolean drawn = drawElement(g, element, context, width, height);
                    valid |= drawn;
                }
            }
            return valid || factory.entries.isEmpty();
        } catch (IllegalArgumentException error) {
            warn(error);
            return false;
        }
    }

    private boolean drawElement(Graphics2D g, Element item, Map<String, Object> env, int screenW, int screenH) {
        try {
            for (ClsExpression wrapperCondition : item.wrapperConditions) {
                if (!truth(value(wrapperCondition, env))) return true;
            }
            if (!truth(value(item.condition, env))) return true;
            long argb = number(value(item.colour, env)).longValue();
            int color = (int) argb;
            if (!item.explicitAlpha && argb >= 0 && argb <= 0xffffff) color |= 0xff000000;
            int x = coordinate(item.positionAnchor.x * screenW + dimension(item.position.x, env));
            int y = coordinate(item.positionAnchor.y * screenH + dimension(item.position.y, env));
            if (item.text != null) {
                String text = ClsExpression.string(value(item.text, env));
                double textScale = dimension(item.textScale, env);
                // A non-positive scale cannot draw the documented
                // glyphs (dimension already refuses non-finite
                // values); refuse before touching the transform so
                // later elements are unaffected.
                if (textScale <= 0) {
                    throw invalid("text scale must be a positive number");
                }
                x -= coordinate(item.offsetAnchor.x * item.font.width(g, text) * textScale);
                y -= coordinate(item.offsetAnchor.y * ClsFont.HEIGHT * textScale);
                if (textScale == 1) {
                    item.font.draw(g, text, x, y, color, truth(value(item.shadow, env)));
                } else {
                    AffineTransform saved = g.getTransform();
                    try {
                        g.translate(x, y);
                        g.scale(textScale, textScale);
                        item.font.draw(g, text, 0, 0, color, truth(value(item.shadow, env)));
                    } finally {
                        g.setTransform(saved);
                    }
                }
            } else {
                BufferedImage drawn = item.image;
                if (item.slides != null) {
                    // frame is the slide index, evaluated in a child
                    // context where frame_count is the loaded slide
                    // count (the shipped CLS sample passes it to
                    // slideshow_frame); it shadows any user variable
                    // of that name inside frame only and does not
                    // leak to other expressions. dimension refuses a
                    // non-finite value; a positive index past the end
                    // wraps (the default frame is monotonic time, so
                    // clamping would freeze after one pass) and a
                    // negative index is the first slide.
                    Map<String, Object> frameEnv = new HashMap<>(env);
                    frameEnv.put("frame_count", (long) item.slides.size());
                    // Remainder before narrowing: (int) Math.floor(...)
                    // saturates at Integer.MAX_VALUE for a finite frame
                    // >= 2^31, so 2147483648 over 3 slides picked
                    // 2147483647 % 3 instead of 2^31 % 3.
                    double frame = Math.floor(dimension(item.frame, frameEnv));
                    drawn = item.slides.get(frame < 0 ? 0
                            : (int) (frame % item.slides.size()));
                }
                int w = coordinate(dimension(item.position.width, env));
                int h = coordinate(dimension(item.position.height, env));
                double u = dimension(item.uv.x, env);
                double v = dimension(item.uv.y, env);
                int iw = drawn.getWidth();
                int ih = drawn.getHeight();
                int u1 = coordinate(u * iw);
                int v1 = coordinate(v * ih);
                int u2 = coordinate((u + dimension(item.uv.width, env)) * iw);
                int v2 = coordinate((v + dimension(item.uv.height, env)) * ih);
                x -= coordinate(item.offsetAnchor.x * w);
                y -= coordinate(item.offsetAnchor.y * h);
                if (w > 0 && h > 0 && u1 != u2 && v1 != v2 && color >>> 24 != 0) {
                    g.drawImage(tintedImage(drawn, color), x, y, x + w, y + h, u1, v1, u2, v2, null);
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
        evaluate(definitions, env, Map.of());
    }

    private void evaluate(Map<String, ClsExpression> definitions, Map<String, Object> env,
                          Map<String, Object> restore) {
        for (var entry : definitions.entrySet()) {
            try {
                env.put(entry.getKey(), value(entry.getValue(), env));
            } catch (IllegalArgumentException error) {
                env.remove(entry.getKey());
                warn(error);
            }
            env.putAll(restore);
        }
    }

    /** The text the Custom Loading Screen wiki gives for an index outside the reported bars. */
    private static final String INVALID_INDEX = "Invalid Index";

    /** Forge's progress bars for the frame being drawn, read by {@code forge_progress_bar_*}. */
    private List<ClsSplash.Bar> bars = List.of();

    private ClsSplash.Bar bar(Object index) {
        long i = number(index).longValue();
        return i < 0 || i >= bars.size() ? null : bars.get((int) i);
    }

    /** The era stream: upstream {@code ClsRandom} seeds {@code seed ^ ((index & 0xffffffff) << 16)}. */
    private static double clsRandom(long seed, long index) {
        return new Random(seed ^ ((index & 0xffff_ffffL) << 16)).nextDouble();
    }

    private Object builtin(String name, List<Object> args) {
        int arity = switch (name) {
            case "memory_used", "memory_max", "memory_free", "memory_total", "has_tips", "tip_count", "generate_seed",
                 "forge_progress_bar_count" -> 0;
            case "forge_progress_bar_title", "forge_progress_bar_message", "forge_progress_bar_percent" -> 1;
            case "tip", "tips", "translate", "floor", "ceil", "round", "abs", "sqrt", "sin", "cos", "log" -> 1;
            case "min", "max", "pow" -> 2;
            case "clamp" -> 3;
            // Era registers both random_int(seed, max) and random_int(seed, index, max).
            case "random_int" -> args.size() == 2 || args.size() == 3 ? args.size() : -1;
            default -> throw invalid("unknown function " + name);
        };
        if (args.size() != arity) throw invalid("wrong arity for " + name);
        Runtime runtime = Runtime.getRuntime();
        return switch (name) {
            case "memory_used" -> (runtime.totalMemory() - runtime.freeMemory()) / 1_048_576L;
            case "memory_max" -> runtime.maxMemory() / 1_048_576L;
            case "memory_free" -> runtime.freeMemory() / 1_048_576L;
            case "memory_total" -> runtime.totalMemory() / 1_048_576L;
            case "forge_progress_bar_count" -> (long) bars.size();
            case "forge_progress_bar_title" -> {
                ClsSplash.Bar bar = bar(args.get(0));
                yield bar == null ? INVALID_INDEX : bar.title();
            }
            case "forge_progress_bar_message" -> {
                ClsSplash.Bar bar = bar(args.get(0));
                yield bar == null ? INVALID_INDEX : bar.message();
            }
            case "forge_progress_bar_percent" -> {
                ClsSplash.Bar bar = bar(args.get(0));
                yield bar == null || bar.total() <= 0 ? 0.0 : Math.clamp((double) bar.step() / bar.total(), 0.0, 1.0);
            }
            case "has_tips" -> !tips.isEmpty();
            case "tip_count" -> (long) tips.size();
            case "tip", "tips" -> tips.isEmpty() ? "" : tips.get(Math.floorMod(number(args.get(0)).longValue(), tips.size()));
            case "generate_seed" -> seed;
            case "translate" -> translations.getOrDefault(ClsExpression.string(args.get(0)), ClsExpression.string(args.get(0)));
            case "random_int" -> {
                long seed = number(args.get(0)).longValue();
                long index = args.size() == 3 ? number(args.get(1)).longValue() : 0L;
                long max = number(args.get(args.size() - 1)).longValue();
                if (max <= 1) yield 0L;
                yield Math.min(max - 1, (int) (clsRandom(seed, index) * max));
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
        warn(error.getMessage());
    }

    private void warn(String message) {
        if (warnings++ < 8) System.out.println("[Facet] FACET_LOADING_SCREEN cls element skipped: " + message);
    }

    private void checkIsReloading(JsonElement element) {
        if (warnedIsReloading || element == null) return;
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            String unquoted = stripQuotedStrings(element.getAsString());
            if (IS_RELOADING.matcher(unquoted).find()) {
                warnedIsReloading = true;
                warn("is_reloading is always false on startup splash");
            }
        } else if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                checkIsReloading(child);
                if (warnedIsReloading) return;
            }
        } else if (element.isJsonObject()) {
            for (var entry : element.getAsJsonObject().entrySet()) {
                checkIsReloading(entry.getValue());
                if (warnedIsReloading) return;
            }
        }
    }

    private static String stripQuotedStrings(String text) {
        if (text.indexOf('\'') < 0 && text.indexOf('"') < 0) return text;
        StringBuilder out = new StringBuilder(text.length());
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < text.length()) i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static JsonObject object(JsonObject data, String key) {
        JsonElement value = data.get(key);
        return value == null ? new JsonObject() : value.getAsJsonObject();
    }

    private static String property(JsonObject data, String key, String fallback) {
        JsonElement value = data.get(key);
        if (value == null) return fallback;
        // getAsString throws UnsupportedOperationException on an object or null and returns the
        // element of a one-item array: only a plain value is a string property.
        if (!value.isJsonPrimitive()) throw invalid("invalid " + key + " field");
        return value.getAsString();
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
