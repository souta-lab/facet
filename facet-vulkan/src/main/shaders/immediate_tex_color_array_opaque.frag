#version 450

#extension GL_EXT_nonuniform_qualifier : enable
layout(early_fragment_tests) in;

// Early-Z opaque form of immediate_tex_color_array.frag (alpha test disabled, no discard).
layout(set = 0, binding = 0) uniform sampler2D u_Textures[];

layout(location = 0) in vec2 v_TexCoord;
layout(location = 1) in vec4 v_Color;
layout(location = 2) in float v_FogDistance;
layout(location = 3) flat in int v_TextureIndex;
layout(location = 0) out vec4 fragColor;

layout(push_constant) uniform PushConstants {
    mat4 u_ProjectionMatrix;
    vec4 u_MvColumn0;
    vec4 u_MvColumn1;
    vec4 u_MvColumn2;
    layout(offset = 112) float u_AlphaRef;
    layout(offset = 116) float u_ColorR;
    layout(offset = 120) float u_ColorG;
    layout(offset = 124) float u_ColorB;
    layout(offset = 128) vec4 u_FogColor;
    layout(offset = 144) vec4 u_FogParams;
    layout(offset = 160) vec4 u_FogRow0;
    layout(offset = 176) vec4 u_FogRow1;
    layout(offset = 192) vec4 u_FogRow2;
} facet;

float facetFogAmount(float distance) {
    int mode = int(facet.u_FogParams.w + 0.5) & 7;
    if (mode == 0) {
        return 0.0;
    }
    float weight;
    if (mode == 1) {
        float scaled = distance * facet.u_FogParams.x;
        weight = clamp(exp(-(scaled * scaled)), 0.0, 1.0);
    } else if (mode == 2) {
        weight = clamp(exp(-(distance * facet.u_FogParams.x)), 0.0, 1.0);
    } else {
        float span = max(facet.u_FogParams.z - facet.u_FogParams.y, 0.000001);
        weight = clamp((facet.u_FogParams.z - distance) / span, 0.0, 1.0);
    }
    return (1.0 - weight) * facet.u_FogColor.a;
}

void main() {
    vec4 colour = texture(u_Textures[nonuniformEXT(v_TextureIndex)], v_TexCoord) * v_Color;
    if (facet.u_AlphaRef < 0.0) {
        colour.rgb = mix(colour.rgb, vec3(facet.u_ColorR, facet.u_ColorG, facet.u_ColorB), -facet.u_AlphaRef);
    }
    float fogAmt = facetFogAmount(v_FogDistance);
    if (fogAmt > 0.0) {
        colour.rgb = mix(colour.rgb, facet.u_FogColor.rgb, fogAmt);
    }
    colour.rgb = mix(colour.rgb, vec3(1.0,0.0,0.0), 0.7); fragColor = colour; // instr1256
}
