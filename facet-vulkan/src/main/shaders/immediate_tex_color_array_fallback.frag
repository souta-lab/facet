#version 450

#extension GL_EXT_nonuniform_qualifier : enable

// Facet - the narrow-device form of immediate_tex_color_array.frag: the bindless-array fragment stage with
// no push block, for a device whose maxPushConstantsSize cannot host the full form's 208-byte range (the
// guaranteed minimum is 128). The alpha test, the combine and the fog are computed exactly as the push form
// computes them, from the same bytes - they arrive as the vertex stage's flat varyings off the record instead
// of out of the push range, the route immediate_tex_color_records.frag already takes for the per-texture pair.

layout(set = 0, binding = 0) uniform sampler2D u_Textures[];

layout(location = 0) in vec2 v_TexCoord;
layout(location = 1) in vec4 v_Color;
layout(location = 2) in float v_FogDistance;
layout(location = 3) flat in int v_TextureIndex;
layout(location = 4) flat in vec4 v_AlphaColour;   // x alpha reference (negative = combine), yzw current colour
layout(location = 5) flat in vec4 v_Matte;         // x alpha-test selector, y combine reference, zw unused
layout(location = 6) flat in vec4 v_FogColour;
layout(location = 7) flat in vec4 v_FogParams;
layout(location = 0) out vec4 fragColor;

/** How much fog this fragment gets: 0 for none, 1 for the fog colour entirely. Mode 0 is "fog off for this batch". */
float facetFogAmount(float distance) {
    int mode = int(v_FogParams.w + 0.5) & 7;
    if (mode == 0) {
        return 0.0;
    }
    float weight;
    if (mode == 1) {        // GL_EXP2: exp(-(density * d)^2), base e - the terrain block's sodium fog uses base 2 here
        float scaled = distance * v_FogParams.x;
        weight = clamp(exp(-(scaled * scaled)), 0.0, 1.0);
    } else if (mode == 2) { // GL_EXP: exp(-density * d)
        weight = clamp(exp(-(distance * v_FogParams.x)), 0.0, 1.0);
    } else {                // GL_LINEAR
        float span = max(v_FogParams.z - v_FogParams.y, 0.000001);
        weight = clamp((v_FogParams.z - distance) / span, 0.0, 1.0);
    }
    return (1.0 - weight) * v_FogColour.a;
}

/**
 * BH-03: the GL alpha comparison, so the fragment stops implementing GREATER alone. The selector arrives in
 * v_Matte.x as the raw GL enum, with 0 meaning "the test is disabled" - no GL enum is 0, so a reference of 0
 * stays distinguishable from a disabled test, which the old {@code alphaRef > 0.0} guard conflated.
 */
bool facetAlphaPass(int func, float alpha, float reference) {
    if (func == 0x0200) return false;              // GL_NEVER
    if (func == 0x0201) return alpha < reference;   // GL_LESS
    if (func == 0x0202) return alpha == reference;  // GL_EQUAL
    if (func == 0x0203) return alpha <= reference;  // GL_LEQUAL
    if (func == 0x0204) return alpha > reference;   // GL_GREATER
    if (func == 0x0205) return alpha != reference;  // GL_NOTEQUAL
    if (func == 0x0206) return alpha >= reference;  // GL_GEQUAL
    return true;                                    // GL_ALWAYS
}

void main() {
    vec4 colour = texture(u_Textures[nonuniformEXT(v_TextureIndex)], v_TexCoord) * v_Color;
    if (v_AlphaColour.x < 0.0) {
        // The alpha test still applies under the combine: GL's COMBINE_ALPHA takes the texture's alpha and the test
        // runs on it. Without this the transparent overlay boxes of a hurt mob (a skeleton's headwear) were drawn as
        // solid tinted boxes. The reference the combine displaced from the push block's offset 112 travels in v_Matte.y.
        if (v_Matte.y > 0.0 && colour.a <= v_Matte.y) {
            discard;
        }
        // The GL_COMBINE interpolate the fixed pipeline applies for the hurt flash and the team outline: a negative
        // alpha reference marks the combine (alpha tests use non-negative references only), the constant sits in the
        // colour slots and its alpha is the mix factor. Alpha comes through unchanged - the combine setup leaves it on
        // unit 0's result.
        colour.rgb = mix(colour.rgb, v_AlphaColour.yzw, -v_AlphaColour.x);
    } else {
        int alphaFunc = int(v_Matte.x + 0.5);
        if (alphaFunc != 0 && !facetAlphaPass(alphaFunc, colour.a, v_AlphaColour.x)) {
            discard;
        }
    }
    colour.rgb = mix(colour.rgb, v_FogColour.rgb, facetFogAmount(v_FogDistance));
    colour.rgb = mix(colour.rgb, vec3(1.0,0.0,0.0), 0.7); fragColor = colour; // instr1256
}
