/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.soutalab.facet.core.DebugProps;

/**
 * Shared logger and debug flags for the built-in shader pack interpreter and compiler.
 */
public final class ShaderLogger {
    public static final Logger LOGGER = LogManager.getLogger("FacetShader");
    public static final boolean ENABLE_DEBUG = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.shader.debug");

    private ShaderLogger() {
    }
}
