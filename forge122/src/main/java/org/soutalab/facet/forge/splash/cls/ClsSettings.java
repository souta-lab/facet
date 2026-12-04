package org.soutalab.facet.forge.splash.cls;

import java.util.ArrayList;
import java.util.List;

record ClsSettings(boolean enabled, String root, List<String> random, int fps) {
    static ClsSettings parse(String config) {
        boolean enabled = true;
        String root = "sample/default";
        int fps = 75;
        List<String> random = new ArrayList<>();
        boolean list = false;
        for (String raw : config.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (list) {
                if (line.equals(">")) list = false;
                else if (random.size() < 128) random.add(line);
                continue;
            }
            if (line.matches("S:random_configs\\s*<")) {
                list = true;
                continue;
            }
            int separator = line.indexOf('=');
            if (separator < 0) continue;
            String key = line.substring(0, separator).strip();
            String value = line.substring(separator + 1).strip();
            switch (key) {
                case "B:use_custom" -> enabled = Boolean.parseBoolean(value);
                case "S:screen_config" -> root = value;
                case "I:fps_limit" -> {
                    try {
                        fps = Math.clamp(Integer.parseInt(value), 2, 300);
                    } catch (NumberFormatException ignored) {
                        // Keep the default for a malformed optional field.
                    }
                }
                default -> { }
            }
        }
        if (list) throw ClsExpression.invalid("unterminated random_configs");
        return new ClsSettings(enabled, root, List.copyOf(random), fps);
    }
}
