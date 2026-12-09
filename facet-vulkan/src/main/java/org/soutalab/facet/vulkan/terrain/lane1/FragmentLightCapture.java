package org.soutalab.facet.vulkan.terrain.lane1;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.soutalab.facet.core.FacetDebugFlags;

/**
 * Fragment-stage OUTPUT capture for q-facet-v040-0928 (successor to q-0919):
 * q-0919's arm of this instrument recorded the INTERPOLATED fragColor varying at
 * fragment-stage entry and found it live (bright) while the presentation stayed
 * black; the fog feed root fix (q-0923) then normalised fragFogFactor, and the
 * presentation STILL stayed byte-identical black (fogaccept3 verdict). The read
 * point therefore moves to the fragment stage's final output: this arm records,
 * per fragment (keyed by gl_FragCoord, same geometry as SampledTexelCapture),
 * the post-multiply, post-fog-mix rgb exactly as assigned to outColor, plus
 * fragFogFactor. Entry = (packUnorm4x8(vec4(rgb, 1.0)), fogFactorBits, stream, 1).
 * A zero/near-black output aggregate pins the seat at or above the FS output
 * (atlas texel / multiply / mix); live output with a black presented readback in
 * the same run pins it to the attachment / blend / present path below this
 * read point. Markers are FACET_FRAGMENT_OUTPUT[_AGG] (the value field keeps
 * the historical name fragColor=). Diagnostic-only; when off, no variant
 * machinery exists.
 */
public final class FragmentLightCapture {
    public static final String PROBE = "facet.debug.fragmentLightCapture";
    public static final int STRIDE = 2048;
    public static final int ROWS = 2048;
    public static final int ENTRY_BYTES = 16;
    public static final long BUFFER_BYTES = (long) STRIDE * ROWS * ENTRY_BYTES;
    public static final int CAPTURE_BINDING = 12;
    public static final int STREAM_AXIS = 1;
    public static final int STREAM_GENERAL = 2;
    private static final int TOP_AGGREGATES = 32;
    private static final boolean ARMED = FacetDebugFlags.probeBool(PROBE);
    private FragmentLightCapture() {}
    public static boolean armed() { return ARMED; }
    public static List<String> aggregate(IntBuffer entries) {
        Map<Long, long[]> aggs = new HashMap<>();
        Map<Long, float[]> fog = new HashMap<>();
        long captured=0, zeroRgb=0, nearBlack=0;
        int total = entries.remaining()/4; int base = entries.position();
        for (int i=0;i<total;i++) {
            int stream = entries.get(base+i*4+2);
            if (stream==0) continue;
            int packed = entries.get(base+i*4);
            float f = Float.intBitsToFloat(entries.get(base+i*4+1));
            long key = ((long)packed & 0xFFFFFFFFL) | ((long)stream<<32);
            long[] a = aggs.computeIfAbsent(key,k->new long[1]); a[0]++;
            float[] fr = fog.computeIfAbsent(key,k->new float[]{Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY});
            fr[0]=Math.min(fr[0],f); fr[1]=Math.max(fr[1],f);
            captured++;
            int rgb = packed & 0x00FFFFFF;
            if (rgb==0) zeroRgb++;
            int r=packed&0xFF,g=(packed>>>8)&0xFF,b=(packed>>>16)&0xFF;
            if (r<=8 && g<=8 && b<=8) nearBlack++;
        }
        List<Map.Entry<Long,long[]>> sorted=new ArrayList<>(aggs.entrySet());
        sorted.sort((a,b)->{int c=Long.compare(b.getValue()[0],a.getValue()[0]); return c!=0?c:Long.compare(a.getKey(),b.getKey());});
        List<String> lines=new ArrayList<>();
        lines.add("FACET_FRAGMENT_OUTPUT captured="+captured+" distinct="+aggs.size()+" zeroRgb="+zeroRgb+" nearBlack="+nearBlack+" stride="+STRIDE+" rows="+ROWS);
        int shown=Math.min(sorted.size(),TOP_AGGREGATES);
        for(int i=0;i<shown;i++){
            Map.Entry<Long,long[]> e=sorted.get(i);
            int packed=(int)(e.getKey()&0xFFFFFFFFL); int stream=(int)(e.getKey()>>>32);
            float[] fr=fog.get(e.getKey());
            lines.add(String.format(Locale.ROOT,"FACET_FRAGMENT_OUTPUT_AGG fragColor=%s count=%d fog=[%.3f,%.3f] stream=%s",
                SampledTexelCapture.texelHex(packed), e.getValue()[0], fr[0], fr[1], stream==STREAM_AXIS?"axis":stream==STREAM_GENERAL?"general":"stream"+stream));
        }
        return lines;
    }
}
