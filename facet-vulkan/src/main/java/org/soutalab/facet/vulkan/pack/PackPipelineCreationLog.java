/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.VulkanContext;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.atomic.AtomicLong;

import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;

/**
 * The paired creation record Q9-5 requires for separating an ANV abort inside a
 * pipeline-generation downcall: one {@code FACET_PACK_PIPELINE_ENTRY} line printed
 * (and flushed) <em>before</em> the create call, and one
 * {@code FACET_PACK_PIPELINE_RETURN} line after it, both under the same generation
 * number. An abort inside the downcall therefore leaves the entry as the last line,
 * and the un-returned call can be matched across attempts by the identity the entry
 * carries: thread, frame, pack and program (the factory's cache key), each stage's
 * SPIR-V hash and entry point, the vertex inputs with full scalar types (the
 * Location 6 entity read of Q9-4), the pipeline layout, the attachment formats of
 * the dynamic-rendering state, and a one-time device header (device name, driver
 * version, API version). The pre-existing {@code FACET_PIPELINE_CREATE} line in
 * {@code VulkanContext} is the post-return summary this record complements: it
 * carries the handle and the cache state, but it is printed only after a successful
 * return, so it can never name the call an abort died in.
 * <p>
 * On by default ({@code -Dfacet.vulkan.packPipelineRecord=false} silences it):
 * creations are one per distinct pipeline state, so the volume is bounded by the
 * pack's program count, not by frames. The entry print flushes deliberately - the
 * record's whole value is surviving the abort it is written for.
 */
final class PackPipelineCreationLog {

    static final boolean ENABLED =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.packPipelineRecord", true);

    private static final AtomicLong GENERATION = new AtomicLong();
    private static volatile String deviceHeader;

    private PackPipelineCreationLog() {
    }

    static long nextGeneration() {
        return GENERATION.incrementAndGet();
    }

    /** Prints the pre-downcall record and flushes, so an abort cannot take it with the process. */
    static void entry(String line) {
        System.out.println(line);
        System.out.flush();
    }

    /** Prints the post-return record (no flush: the process provably survived the call). */
    static void returned(String line) {
        System.out.println(line);
    }

    /** {@return the first 16 hex chars of the SHA-256 of the module words}, or "-" for no module. */
    static String spirvHash(int[] words) {
        if (words == null) {
            return "-";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] word = new byte[4];
            for (int value : words) {
                word[0] = (byte) value;
                word[1] = (byte) (value >>> 8);
                word[2] = (byte) (value >>> 16);
                word[3] = (byte) (value >>> 24);
                digest.update(word);
            }
            byte[] hash = digest.digest();
            StringBuilder out = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                out.append(Character.forDigit((hash[i] >>> 4) & 0xF, 16));
                out.append(Character.forDigit(hash[i] & 0xF, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            return "unhashable";
        }
    }

    /** {@return the one-time device identity header} (name, raw driver version, API version). */
    static String deviceHeader(VulkanContext context) {
        String header = deviceHeader;
        if (header == null) {
            synchronized (PackPipelineCreationLog.class) {
                header = deviceHeader;
                if (header == null) {
                    header = readDeviceHeader(context);
                    deviceHeader = header;
                }
            }
        }
        return header;
    }

    private static String readDeviceHeader(VulkanContext context) {
        try (var props = VkPhysicalDeviceProperties.calloc()) {
            vkGetPhysicalDeviceProperties(context.physicalDevice(), props);
            int api = props.apiVersion();
            return props.deviceNameString()
                    + " driver=0x" + Integer.toHexString(props.driverVersion())
                    + " api=" + ((api >>> 22) & 0x3FF) + "." + ((api >>> 12) & 0x3FF)
                    + "." + (api & 0xFFF);
        } catch (RuntimeException | LinkageError unreadable) {
            return "device=unreadable";
        }
    }
}
