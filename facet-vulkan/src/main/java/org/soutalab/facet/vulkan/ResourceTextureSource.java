package org.soutalab.facet.vulkan;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Where pack custom textures addressed by resource location
 * ({@code namespace:path}, the {@code CustomTextureData.ResourceData} form) get
 * their bytes.
 * <p>
 * A shader pack can point a custom texture at a game resource instead of a
 * pack file - {@code texture.composite.foo = somepack:textures/foo.png}. The
 * pack model lives in this module, which does not depend on the game, and
 * until this bridge existed nothing read those declarations at all: the data
 * object was produced at parse time and silently skipped at upload time, so
 * the sampler fell to the 1x1 white fallback (hunt H3-05 evidence 4). The
 * game side installs a provider that reads through the live resource manager
 * - resource packs included, which is the Iris semantics - the same direction
 * {@link LightmapIdSource} already travels, with {@code forge122} depending
 * on this module rather than the reverse.
 */
public final class ResourceTextureSource {

    /**
     * One resolved resource texture: PNG bytes plus its mcmeta filtering.
     * <p>
     * Ownership contract, the same one {@code CustomTextureData} states: the
     * record <em>takes ownership</em> of {@code pngBytes} - the provider must
     * not retain or mutate the array after handoff - and {@code pngBytes()}
     * answers a <em>borrowed read-only view</em> consumers must not mutate.
     * Nothing is cloned: the installed provider hands over a fresh
     * {@code IOUtils.toByteArray} result it does not retain, and the bytes are
     * read once, at pack-load time, into the {@code PngData} handoff. If a
     * future provider is genuinely untrusted or retains its array, clone once
     * at that boundary rather than at every layer.
     */
    public record ResourceTexture(byte[] pngBytes, boolean blur, boolean clamp) {
        public ResourceTexture {
            // A provider answering with null bytes is a failed load, but
            // unchecked it escaped load()'s failure census and fallback:
            // the non-null record was handed on as a resolved texture and
            // the null only died unnamed at decode/upload. Refusing here,
            // inside the provider call, routes it through that same
            // census-and-fallback path as any other provider failure.
            Objects.requireNonNull(pngBytes, "pngBytes");
        }
    }

    /** Loads one resource location's texture, or returns null when it cannot. */
    @FunctionalInterface
    public interface Provider {
        ResourceTexture load(String namespace, String location);
    }

    private static volatile Provider provider;

    /**
     * How many provider calls have failed, and the first failure's description.
     * A failing provider answers exactly like an absent one (null, which keeps
     * the parse-time {@code ResourceData} and its fallback behaviour) - that
     * answer is the right behaviour, but without this census it is also
     * indistinguishable from absence, the failure shape {@link LightmapIdSource}
     * already records for its own suppliers.
     */
    private static final AtomicLong PROVIDER_FAILURES = new AtomicLong();
    private static volatile String firstProviderFailure;

    private static void noteProviderFailure(Throwable error) {
        PROVIDER_FAILURES.incrementAndGet();
        if (firstProviderFailure == null) {
            synchronized (ResourceTextureSource.class) {
                if (firstProviderFailure == null) {
                    firstProviderFailure = String.valueOf(error);
                }
            }
        }
    }

    /** {@return how many installed-provider calls have failed since the last reset}. */
    public static long providerFailures() {
        return PROVIDER_FAILURES.get();
    }

    /** {@return the first provider failure's description, or null when none has been recorded}. */
    public static String firstProviderFailure() {
        return firstProviderFailure;
    }

    /** Clears the failure census; for tests. */
    static void resetProviderFailuresForTest() {
        PROVIDER_FAILURES.set(0L);
        firstProviderFailure = null;
    }

    private ResourceTextureSource() {
    }

    /** Installs the provider the game side provides; the last installation wins. */
    public static void install(Provider installed) {
        provider = installed;
    }

    /**
     * {@return the texture at {@code namespace:location}, or null when no
     * provider is installed, the resource does not exist, or the provider
     * failed}. A provider failure must not take pack loading down with it:
     * null keeps the caller's existing fallback behaviour.
     */
    public static ResourceTexture load(String namespace, String location) {
        Provider current = provider;
        if (current == null) {
            return null;
        }
        try {
            return current.load(namespace, location);
        } catch (RuntimeException | LinkageError error) {
            noteProviderFailure(error);
            return null;
        }
    }
}
