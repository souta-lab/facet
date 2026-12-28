package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * {@code renameReservedWords} ran one whole-source scan per reserved word
 * (sample, new, and sampler from GLSL 4.00), copying the shader again for
 * each word that renamed. One merged pass now shares a single
 * {@code indexOf("sample")} stream between sample and sampler and merges
 * it with the {@code new} stream in source order. The ruling must stay
 * exactly the per-word scans': whole words only between ASCII word
 * boundaries, the sampler version gate, refused occurrences advancing by
 * one, replacements never rescanned, and a source with nothing to rename
 * returned untouched.
 */
class GlslTransformUtilsReservedWordMergedPassContractTest {

    @Test
    void interleavedWordsRenameInSourceOrder() {
        assertEquals("glsm_renamed_new glsm_renamed_sampler glsm_renamed_sample"
                        + " glsm_renamed_new glsm_renamed_sample glsm_renamed_sampler",
                GlslTransformUtils.renameReservedWords(
                        "new sampler sample new sample sampler", 450));
        assertEquals("glsm_renamed_sample.glsm_renamed_new,glsm_renamed_sampler",
                GlslTransformUtils.renameReservedWords("sample.new,sampler", 400));
    }

    @Test
    void samplerGateAndSamplePrefixKeepTheirRuling() {
        String source = "uniform sampler s; float sample = 1.0; float new = 2.0;";
        assertEquals("uniform sampler s; float glsm_renamed_sample = 1.0;"
                        + " float glsm_renamed_new = 2.0;",
                GlslTransformUtils.renameReservedWords(source, 399));
        assertEquals("uniform glsm_renamed_sampler s; float glsm_renamed_sample = 1.0;"
                        + " float glsm_renamed_new = 2.0;",
                GlslTransformUtils.renameReservedWords(source, 400));
    }

    @Test
    void nearMissesStayUntouchedAndAbsentReturnsTheSource() {
        String source = "samples xsample sample_count sampler1 sampler2D samplerr"
                + " _new new_ newsampler samplenew SAMPLE Sample";
        assertSame(source, GlslTransformUtils.renameReservedWords(source, 450));
    }

    @Test
    void refusedOccurrenceDoesNotHideALaterWord() {
        assertEquals("xsample glsm_renamed_sample newsampler glsm_renamed_sampler"
                        + " xnew glsm_renamed_new",
                GlslTransformUtils.renameReservedWords(
                        "xsample sample newsampler sampler xnew new", 450));
    }

    @Test
    void nonAsciiNeighboursRenameAndReplacementsAreNotRescanned() {
        assertEquals("églsm_renamed_sampler glsm_renamed_sampleé glsm_renamed_new",
                GlslTransformUtils.renameReservedWords("ésampler sampleé new", 450));
        assertEquals("glsm_renamed_sample glsm_renamed_sampler glsm_renamed_new"
                        + " glsm_renamed_sample",
                GlslTransformUtils.renameReservedWords(
                        "glsm_renamed_sample glsm_renamed_sampler glsm_renamed_new sample",
                        450));
    }

    @Test
    void nullStillThrows() {
        assertThrows(NullPointerException.class,
                () -> GlslTransformUtils.renameReservedWords(null, 450));
    }
}
